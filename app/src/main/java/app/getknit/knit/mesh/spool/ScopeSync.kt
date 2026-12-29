package app.getknit.knit.mesh.spool

import androidx.annotation.VisibleForTesting
import app.getknit.knit.fieldlog.FieldEvent
import app.getknit.knit.fieldlog.FieldRecorder
import app.getknit.knit.mesh.CarriedFrame
import app.getknit.knit.mesh.ForwardStore
import app.getknit.knit.mesh.MeshMetrics
import app.getknit.knit.mesh.PRESENCE_LINGER_MS
import app.getknit.knit.mesh.SPOOL_COVER_MS
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.crypto.scope.SpoolPow
import app.getknit.knit.mesh.everyRound
import app.getknit.knit.mesh.isPresenceEvidence
import app.getknit.knit.mesh.isRouteEvidence
import app.getknit.knit.mesh.protocol.CommonsPost
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.runCatchingUnlessCancelled
import app.getknit.knit.mesh.runRound
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

/**
 * The local content-addressed blob store, as much of it as the Internet plane needs (spec §9.5).
 * Implemented over `BlobRepository`; kept as a seam so [ScopeSync] stays Android-free and testable.
 */
interface ScopeBlobs {
    suspend fun has(aHash: String): Boolean

    suspend fun bytes(aHash: String): ByteArray?

    /** The stored length of [aHash] (its `A`), or null when it is not held: what a ticket's `am` is measured against. */
    suspend fun size(aHash: String): Int? = bytes(aHash)?.size

    /** Stores bytes already checked against [aHash], and screens them exactly as a radio pull does (#109). */
    suspend fun save(
        aHash: String,
        mime: String,
        bytes: ByteArray,
    )

    /**
     * Whether this device's own screening refused [aHash] (content filtering on, verdict explicit), so its
     * bytes were dropped on purpose and fetching them again would only drop them again. The default refuses
     * nothing.
     */
    suspend fun refused(aHash: String): Boolean = false

    /**
     * Whether the conversation [conversationId] (a DM scope's peer, a group scope's group) is accepted, not a message
     * request (#282, `Conversations.isAccepted`): an accepted scope's attachments are never [held], so a round asks no
     * more. The default accepts everything.
     */
    suspend fun accepted(conversationId: String): Boolean = true

    /**
     * Whether [aHash], which this phone lacks and found in the scope of [conversationId], a message request not accepted,
     * waits for its acceptance (#282, `RequestHold`): no row naming it is ours, tapped or an accepted conversation's. The
     * default holds nothing.
     */
    suspend fun held(
        aHash: String,
        conversationId: String,
    ): Boolean = false
}

/** Opens WebSocket sessions to spools. The one seam the OkHttp adapter implements. */
interface SpoolDialer {
    /** Connects to [url], or null when the socket could not be opened. */
    suspend fun dial(url: String): SpoolSocket?

    /**
     * Reads what the spool at [url] is running from its `GET /source` document (see [SpoolSoftware]), or
     * null when it serves none. Diagnostics only — nothing about the plane depends on the answer, which is
     * why the default is "we did not ask" and a fake spool need not serve it.
     */
    suspend fun fetchSoftware(url: String): SpoolSoftware? = null
}

/** An open spool socket: a [SpoolLink] to write to plus its inbound stream, closed when the socket dies. */
interface SpoolSocket : SpoolLink {
    val incoming: ReceiveChannel<ByteArray>

    /**
     * Why the socket ended, once [incoming] is closed — a protocol close code (`4001 auth`), a transport
     * failure, or null while it is still open. Without this the most common field failures are invisible:
     * a spool that rejects our token closes 4001 before saying anything, which otherwise looks exactly
     * like "not connected yet".
     */
    val closeReason: String? get() = null

    /**
     * How long the spool asked us to wait before dialling again (its `Retry-After`), or null when it
     * asked for nothing — which is every case but a transport-layer refusal. A hint, not a contract:
     * the reconnect loop takes it as a floor and keeps its own backoff and jitter on top.
     *
     * Defaulted so the hand-rolled fakes above the seam stay one-method objects.
     */
    val retryAfterMs: Long? get() = null
}

/**
 * One scope's convergence state at one spool: the two digests that must agree, plus the quarantine size.
 * [label] is what the scope is *of* — a DM peer's node id or a group id.
 *
 * [converged] is plain digest equality, so read it together with [retiring]: a retiring scope is drained
 * but never refilled (spec §3.1/§3.3), so it legitimately sits at `local > spool` and reports **false**
 * for the whole drain window. That is the scope working as designed, not divergence.
 *
 * [localCount] is the population our digest is folded over — custody-held **plus** [accountedCount], the
 * blobs the spool holds that our custody never will (§9.6). Counting them keeps `localCount ==
 * spoolCount` meaning "converged" once the aged band is accounted for, which is what the soak oracle and
 * the debug bridge read.
 *
 * [peerSeenAt] is the one field here that describes the **peer** rather than the spool, and the only
 * honest basis for saying this scope is a live path to anyone: everything else above is true of a scope
 * whose peer has not opened the app in a month, because a scope is derived from the pairwise ratchet root
 * and stays subscribed and converged regardless. Null until this peer has put a *recent* frame of its own
 * into the scope (ADR 2026-09.2ajk).
 */
class ScopeStatus(
    val scopeHex: String,
    val label: String,
    val localCount: Int,
    val spoolCount: Int,
    /** The anchor this spool last answered for the scope matches ours; false until it has answered one. */
    val converged: Boolean,
    val invalidCount: Int,
    val retiring: Boolean,
    val accountedCount: Int = 0,
    val peerSeenAt: Long? = null,
    /**
     * When this scope's peer last gave **route** evidence here (ADR 2026-11.b9q8, `isRouteEvidence`): a blob it pushed
     * this moment (a live `event` new to us) or one under 15 minutes old, never one this device uploaded. A pulled frame
     * stamps its own `sentAt` if that is earlier than our clock, so the cover counts from the evidence, not the fetch.
     * What the LoRa cover, `AckSync` and `ReadSync` read; never later than [peerSeenAt].
     */
    val peerLiveAt: Long? = null,
    /** How many blobs the peer wrote that this device uploaded here and remembers ([SpoolUploadLedger]), for the bridge. */
    val ownUploads: Int = 0,
    /** A pair scope (spec §3.5) — it shares its [label] with the DM scope that supersedes it. */
    val pair: Boolean = false,
    /**
     * A DM scope of our own reset that the peer has not answered (`Scope.resetInit`, ADR 2026-10.j67x): we push
     * into it, but the peer derives it only once it adopts the reset, so it is no coverage yet ([RelayReach]).
     */
    val pendingReset: Boolean = false,
)

/**
 * One spool's live state, for the Diagnostics screen, the relay settings screen and the debug bridge.
 *
 * [connected] means the hello exchange completed on a socket that is still open — not that a socket
 * exists. The distinction is the whole difference between a relay and a route that swallows the
 * upgrade: a captive or filtered Wi-Fi the platform still calls validated holds a socket for the entire
 * connect timeout with nothing coming back, and counting that as connected made the plane, the chat
 * header and every coverage rule say "live" about a relay that had never answered (work item 50).
 *
 * [lastError] is the most recent `err` code this spool answered with — the difference between
 * "connected but idle" and "connected and refusing us", which is otherwise invisible and is exactly
 * what a field test needs (`quota`, `pow` and `rate` all present as a scope that simply never
 * converges) — or one of the client's own verdicts on it: [ScopeSync.UNREACHABLE] (no response of any
 * kind came back from the route, or the URL could not be dialled at all), [ScopeSync.NO_HELLO] (the
 * socket opened and the spool never said hello), [ScopeSync.OVERLONG_LISTING],
 * [SpoolConnection.UNRESPONSIVE], and `too_large` when its `maxRecord` could not carry our SUB.
 *
 * [dialFailures] counts the sessions in a row that ended without a completed hello, and is 0 the moment
 * one completes. A relay that has failed twelve dials running is in a different state from one that
 * missed a single reconnect, and the number is what tells a field log the two apart.
 *
 * [maxAttachBytes] is this spool's HELLO-advertised per-scope attachment budget, or **null** when it
 * advertised no attachment support at all (spec §7.3 — the three limits arrive together or not at all,
 * and a client must not send an attachment record to a spool that omitted them). Null is therefore not
 * "unknown" but "this spool carries frames only", which is what lets the UI say so before a send rather
 * than leaving a photo silently un-relayed. It is null while disconnected for the same reason a hello
 * has not happened yet.
 */
class SpoolStatus(
    val url: String,
    val connected: Boolean,
    val powBits: Int,
    val lastError: String?,
    val scopes: List<ScopeStatus>,
    val maxAttachBytes: Int? = null,
    // The commons rooms this spool advertised in its HELLO (§7.4), null while disconnected or when it runs none:
    // what the relay row's Join and an invite's preview read, by the room's tag.
    val adverts: CommonsAdverts? = null,
    // The joined commons bound here that this spool runs, by conversation id: each one's own advertised name,
    // pinned bounds and `attach` (S-7.4-5). A stale room is not in it.
    val rooms: Map<String, SpoolCommonsInfo> = emptyMap(),
    // The joined commons bound here that this spool does not run, by conversation id: the invite was rotated
    // (its answers showed the room is not this spool's commons), or its HELLO does not advertise it. Kept across a
    // disconnect for the probe's half — what the spool said stays true of the invite we hold.
    val staleCommons: Set<String> = emptySet(),
    // What this spool answered at `/source`, null until that lands and while disconnected: a build is a fact
    // about the live connection like every other field here, not a remembered one.
    val software: SpoolSoftware? = null,
    val dialFailures: Int = 0,
    /**
     * When this worker last began a dial, on the plane's clock (epoch ms), or null before its first. The
     * reconnect curve's own oracle: two consecutive readings are the wait the worker actually took, which
     * `dialFailures` alone cannot say. Diagnostics only.
     */
    val lastDialAt: Long? = null,
    /**
     * What this connection's HELLO said about entitlement tickets and STUN (experimental, docs/VOICE_CALLS.md §2.6):
     * whether it takes tickets, the STUN URIs it advertised (as [SpoolConnection.stun] holds them), and where this
     * connection stands with a ticket. Facts about the live connection, so none while disconnected.
     */
    val ent: Boolean = false,
    val stun: List<String> = emptyList(),
    val ticket: SpoolTicketState = SpoolTicketState.None,
    /** Whether this connection's HELLO said the spool issues TURN credentials (`turn`, docs/VOICE_CALLS.md §2.1). */
    val turn: Boolean = false,
    /**
     * The TURN servers this connection's HELLO names, as entries in server order (`turnHosts`, S-7.6-48;
     * [SpoolConnection.turnHosts]): what the phone measures where [turnForUs] holds (C-7.6-52). Empty while
     * disconnected and for a spool that names none.
     */
    val turnHosts: List<String> = emptyList(),
    /**
     * Whether a `turnreq` from this phone would be answered here (S-7.6-16): the spool issues TURN, and either does not
     * gate it behind a ticket or this connection holds one with bit 0 of `fl` — [TurnAsk]'s rule without its scope
     * clause, which is per peer. What "Relay all calls" is offered on. False while disconnected.
     */
    val turnForUs: Boolean = false,
    /** This connection's HELLO cast bounds (docs/VOICE_CALLS.md §2.7), or null when the spool fans out no casts. */
    val cast: SpoolCastInfo? = null,
    /** This connection's HELLO sig bounds (§7.8), or null when the spool fans out no sigs. */
    val sig: SpoolSigInfo? = null,
    /** The `fl` bits this connection's HELLO gates behind a ticket (`SpoolHello.ticketGates`); 0 while disconnected. */
    val entGates: Long = 0L,
    /**
     * Whether this connection takes this phone's attachment uploads (C-7.6-24): what the chat's "Nearby only" marker
     * reads beside [maxAttachBytes], which stays the download capability. [SpoolUploads.Open] while disconnected,
     * where [maxAttachBytes] is null anyway.
     */
    val uploads: SpoolUploads = SpoolUploads.Open,
    /**
     * The most chunks an attachment of this phone's may have to go up here (C-7.6-32), from the live files ticket's `am`
     * ([SpoolConnection.uploadLimitChunks]), or null for no limit beyond [maxAttachBytes]. Null while disconnected.
     */
    val uploadLimitChunks: Int? = null,
    /**
     * What this relay's last hello in this process said about attachments, kept while it is down: whether it carried
     * them ([seenAttachments]) and which `fl` bits it gated ([seenGates]). Null before the first hello. What a photo
     * staged while the relay is down is sized by (`data/relay/FreeUploads`).
     */
    val seenAttachments: Boolean? = null,
    val seenGates: Long? = null,
)

/**
 * One spool's part in a call's TURN ask: its [host] for the log, the [connection] to ask (null when it is an `ent`
 * spool with no ticket and is skipped), and whether the ask rides a ticket — those go first.
 */
internal class TurnAsk(
    val host: String,
    val connection: SpoolConnection?,
    val ticketed: Boolean,
)

/**
 * One TURN credential a call's ask brought back: the [reply], and the TURN servers its spool names ([hosts], HELLO
 * `turnHosts` in server order, empty for a spool that names none) — what the call ranks it among (C-7.6-53). Kept in
 * the order the spools were asked in, ticketed first. Never logged: the reply is a credential.
 */
class TurnIssue(
    val reply: SpoolReply.Turn,
    val hosts: List<String>,
)

/**
 * Whether a group mesh call's chunks would cross the spools now, and if not whether a spool is the reason
 * ([ScopeSync.groupCastReach], docs/VOICE_CALLS.md C-3.15-21). In order of precedence: some connected spool hosting the
 * group's current scope would carry a chunk ([CARRIED]); one would, but gates casts by ticket and nobody holds one
 * ([LOCKED]); the ones hosting it carry no casts at all ([NO_CASTS]); or none hosting it is connected and subscribed
 * ([NONE]).
 */
enum class GroupCastReach { CARRIED, LOCKED, NO_CASTS, NONE }

/**
 * The Internet plane: `docs/SPOOL_PROTOCOL.md`'s member half. A custody-plane sibling of
 * [app.getknit.knit.mesh.ForwardSync] — deliberately **not** a third `MeshTransport`, because that seam
 * is peer-addressed and radio-shaped while a scope has no neighbors (ADR 019).
 *
 * One multiplexed connection per configured spool, every scope subscribed on each, and the §9.1 heal
 * loop running per (spool, scope): compare the spool's digest against ours, LIST on mismatch, PULL what
 * we lack, PUSH what it lacks. Inbound blobs that survive §4.4 validation re-enter delivery through the
 * ordinary custody re-serve path, so flood-dedup, roster vetting, persistence, receipts and the onward
 * mesh relay are all unchanged — one Internet-connected member bridges a whole radio island in both
 * directions with zero new delivery semantics (§9.4).
 *
 * Pure: the socket, the custody store, identity, the carry-authentication gate and the delivery sink are
 * all injected, so the whole plane runs against an in-process fake spool in unit tests.
 */
@Suppress("LongParameterList") // the collaborator set is the seam list; every one is injected for testability
class ScopeSync(
    private val registry: ScopeRegistry,
    private val dialer: SpoolDialer,
    private val store: ForwardStore,
    private val selfId: suspend () -> String,
    // The relays dialled whatever the scopes name (`ScopeSpools.base`: the person's own relays and the home); empty (the
    // plane switched off, or nothing configured) parks every worker. Each scope's own relays ([Scope.spools]) join them.
    private val urls: suspend () -> List<String>,
    // The mesh's own carry gate — pinned sender key, signature valid. Reused rather than
    // re-implemented so a spool-delivered frame is authenticated by exactly the rule the radios use.
    private val canCarry: suspend (WireEnvelope, RelayEnvelope) -> Boolean,
    // The mesh bridge: `MeshRouter.handleInbound`. Dedup, delivery, custody, and relay live behind it. [Bridged.ADMITTED] when
    // the router admitted this copy and ran it to the end; [Bridged.NOT_ADMITTED] when it was a duplicate or refused: only an
    // admitted copy's own open says anything about the frame, which is what [accountedLedger] may record (ADR 2026-11.p76f).
    // [Bridged.UNTESTED] when it was a duplicate the router could not hand to the sealed-again test (its queue full), which
    // is held back and pulled again (the session-set contract §4, "every route reaches the test").
    private val deliver: suspend (WireEnvelope, RelayEnvelope, String) -> Bridged,
    // Whether the sealed-again test would take a copy (`InboundPipeline.sealedAgainCandidate`: a set peer's DM to us under
    // an id that peer's row holds or the user deleted). Only such an [Bridged.UNTESTED] copy is held back to be pulled again
    // (the session-set contract §4); any other is accounted, as a duplicate always was. The default takes none.
    private val sealedAgainCandidate: suspend (RelayEnvelope) -> Boolean = { false },
    // How many copies the router's seen-copy queue has room for before it is half full (`MeshManager`). A copy held back
    // untested waits for room, past the dedup window too, before it is pulled again, and each scope's round releases at most
    // this many: back-pressure from the queue's own drain, so a flood that keeps the queue full costs no repeated pulls, and a
    // copy released past the room comes back untested and is held again (the session-set contract §4). The default has room
    // for every one.
    private val seenCopyRoom: () -> Int = { Int.MAX_VALUE },
    // The local blob store, for attachments (§4.5/§9.5). Null switches the attachment half off
    // entirely — the frame plane is unaffected, which is what keeps this additive.
    private val blobs: ScopeBlobs? = null,
    // Fired once an attachment's bytes are in hand and [ScopeBlobs.save] has screened them, so the adopt
    // checks, the message row and the UI run the same path a radio pull takes. `InboundPipeline::onObtained`
    // in the app.
    private val onAttachmentObtained: suspend (String) -> Unit = {},
    // Whether the radios are still carrying an attachment we hold, so its bytes need not cross the
    // Internet this round (§9.5). A deferral, never a veto — see [AttachmentDeferPolicy]. The default
    // never defers, which is the pre-gate behaviour every existing test asserts.
    private val deferAttachment: suspend (Scope, ScopeAttachments.Ref) -> Boolean = { _, _ -> false },
    // Whether a DM attachment we hold is one its recipient provably holds, over a short-range radio, so it never
    // crosses the Internet at all (§9.5, C-9.5-6's exception; [AttachmentDeferPolicy.proved], ADR 2026-10.vy27). The
    // default proves nothing, which is the pre-proof behaviour every existing test asserts.
    private val provedAttachment: suspend (Scope, ScopeAttachments.Ref) -> Boolean = { _, _ -> false },
    // Whether a DM attachment of ours is inside its proof round, asked only on a connection whose uploads are locked:
    // there the lock would settle it first and wake the ticket refresher for an upload the proof may yet spare
    // ([AttachmentDeferPolicy.holdsForProof], ADR 2026-10.vy27). The default holds nothing.
    private val holdsForProof: suspend (Scope, ScopeAttachments.Ref) -> Boolean = { _, _ -> false },
    // The commons half (§7.4): the joined rooms' own posts and their member roster. Null switches it off —
    // no commons scope is ever derived without it, so the frame plane is unaffected.
    private val commons: CommonsStore? = null,
    // Whether the mesh has pinned a key for this node id — the one question `canCarry` folds into a bare
    // `false`. A commons post from a sender not pinned *yet* is deferred for the profile that is on its
    // way, never quarantined as a forgery.
    private val hasKey: suspend (String) -> Boolean = { true },
    // The commons door: a verified post (a chat or a reaction), its decoded content, its conversation, the source.
    // Posts never go through [deliver] — that door relays onto the radios, and a commons post lives on its spool.
    private val deliverCommons: suspend (RelayEnvelope, CommonsPost, String, String) -> Unit = { _, _, _, _ -> },
    // A node's frame (profile or post) was pulled from a commons: (conversationId, nodeId).
    private val onCommonsMember: suspend (String, String) -> Unit = { _, _ -> },
    // A commons refused our own profile as tombstoned — count-evicted inside the republish window — so a
    // fresh stamp is owed now rather than at the 12 h mark.
    private val onOwnProfileTombstoned: suspend () -> Unit = {},
    // The set of DM/pair peers a connected spool is currently a path to, at [presenceLingerMs] — fired
    // (on the caller's coroutine) only when it changes: a fresh stamp, a connect or disconnect, or the tick
    // that lets one lapse (ADR 2026-09.y5f3). `MeshManager` turns it into the LoRa plane's Internet cover
    // and `AckSync`'s spool route. Never a delivery gate — nothing here is.
    private val onPresenceChanged: (Set<String>) -> Unit = {},
    private val presenceLingerMs: Long = SPOOL_COVER_MS,
    // Whether the phone has a validated route to the Internet right now (`InternetGate.isOnline`). Read
    // before every dial: with no route a dial can only fail, and would count against a relay that did
    // nothing. The default never says no, which is every test and every build without the gate.
    private val online: () -> Boolean = { true },
    private val metrics: MeshMetrics = MeshMetrics(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val jitter: () -> Long = { Random.nextLong(RECONNECT_JITTER_MS) },
    // The two `delay`s a calendar-only transition waits on: the timed round ([TICK_INTERVAL_MS]) and the
    // re-look at an attachment a round could not finish ([ATTACHMENT_RETRY_MS]). A jumped clock cannot move
    // a `delay`, so the multi-node JVM harness (`mesh/lab`) shortens them for the scenario that waits on one;
    // production wiring takes the defaults.
    private val tickIntervalMs: Long = TICK_INTERVAL_MS,
    private val attachmentRetryMs: Long = ATTACHMENT_RETRY_MS,
    // The entitlement tickets this device holds (experimental, docs/VOICE_CALLS.md §2.6, ADR 2026-10.xkp4): each
    // connection to an `ent` spool presents its host's ticket right after the hello, and again the moment a different
    // one is imported. Null presents nothing, for the tests that do not ask. Every build passes the store, release
    // included: there nothing imports into it (the import doors and the refresher sit behind `ANYWHERE_WIRED`), so a
    // release phone holds no ticket and is locked out of uploads on a files-gated spool, as an unticketed one is.
    private val tickets: SpoolTickets? = null,
    // A relay URL where an upload of this phone's was just settled as locked `missing` or `expired` behind the files
    // gate (C-7.6-27): the ticket refresher's reason to ask now rather than on its schedule, and a free key's only one.
    // Called on the worker's coroutine, possibly once per attachment in a round; the receiver de-duplicates.
    private val onUploadWanted: (String) -> Unit = {},
    // Where the plane says what it did with a ticket and a TURN ask (the app's `ScopeSync` logcat tag). Never handed
    // a ticket, a credential or a token: hosts, outcome words and counts only.
    private val log: (String) -> Unit = {},
    // The field log (ADR 2026-10.a239): each spool's hello, session end, failed dial and new `err` code, under the
    // relay's pseudonym. Its 5-minute sample reads [status] from the session's side.
    private val field: FieldRecorder = FieldRecorder.NONE,
    // The relays a worker runs for, whenever the set changes ([reconcile]): the ticket refresher's "relays in use".
    private val onRelaysChanged: (Set<String>) -> Unit = {},
    // The TURN servers this phone would measure (C-7.6-52), whenever the set changes: the union of `turnHosts` over the
    // connected spools that would issue it TURN ([SpoolStatus.turnForUs]), each entry once. Fired from a worker's
    // session as its hello and ticket settle and as it ends, never on a timer.
    private val onTurnHosts: (List<String>) -> Unit = {},
    // The peer-written blobs this device uploaded (ADR 2026-11.b9q8), across a restart: a blob we pull back is never the
    // peer's presence. The default remembers nothing, which is every test that does not ask.
    uploads: SpoolUploadLedger = SpoolUploadLedger.None,
    // §9.6's accounted set across a restart ([SpoolAccountedLedger]): a DM or pair blob handled once is not pulled and
    // re-delivered again by the next process. The default remembers nothing, which is the in-memory set C-9.6-4 allows.
    private val accountedLedger: SpoolAccountedLedger = SpoolAccountedLedger.None,
    // Whether the last open of this envelope id failed in a way later state may cure (`InboundPipeline.mayOpenLater`):
    // such a frame stays accounted in memory but is never written to [accountedLedger], so a restart re-pulls it once,
    // its only second chance once custody refused it. Read right after [deliver] admitted the copy, so the answer is that
    // copy's own. The default says no.
    private val openLater: (String) -> Boolean = { false },
    // Whether a group mesh call's frames ride the group's scope as casts (ADR 2026-12.f92p, `CallWiring.GROUP_CASTS_WIRED`):
    // off, the cast set is the DM walkie's alone, both ways. The default is off, which is every test that does not ask.
    private val groupCasts: Boolean = false,
    // Whether the call layer holds a talk key from this sender in a session of this group (groupId, senderId): a `gtalk`
    // cast it does not is dropped before its signature is checked, so a member casting junk chunks costs every online
    // member an AEAD open and no more (ADR 2026-12.f92p, the security design pass). The default wants every chunk.
    private val groupTalkWanted: (String, String) -> Boolean = { _, _ -> true },
    // Our own `pqkeys` as the spool carries it (ADR 2026-11.d97g, the pqxdh contract §5; [SpoolPqKeys.current]): the one
    // persisted wrapper of our published frame, re-wrapped and stored first when it is half the given TTL old. Null while
    // post-quantum is off or nothing is published. The default has none, which is every test that does not ask.
    private val ownPqKeys: suspend (ttlMs: Long) -> CarriedFrame? = { null },
    // Whether a DM or pair scope's peer is one to keep our `pqkeys` live for: its pinned profile carries `CAP_PQ`. A build
    // without the bit quarantines the frame, so it is never sent one. The default says no.
    private val pqCapable: suspend (peerId: String) -> Boolean = { false },
    // Which of the given DM ids to [peerId] have their message row present and ticked ([ResealHold.dropAcked]), asked once
    // per held peer a round: a held re-seal whose DM was acked leaves the hold, and one whose row is missing stays until
    // its TTL. `MeshManager` reads the rows' tick, which a sealed receipt sets and custody's `onAck` never sees for a DM.
    // The default acks none.
    private val ackedAmong: suspend (peerId: String, ids: Set<String>) -> Set<String> = { _, _ -> emptySet() },
    // Which of the given DM ids to [peerId] still have a message row: a held re-seal whose row was deleted leaves the hold,
    // so a DM the person deleted is never pushed (the relay-reroot contract, revision 7). Read beside [ackedAmong], once
    // per held peer a round. The default keeps every row.
    private val existingAmong: suspend (peerId: String, ids: Set<String>) -> Set<String> = { _, ids -> ids },
    // The id hex of the DM scope [peerId]'s current session root derives, or null with none to judge by
    // ([ResealHold.retainScope]): a held re-seal sealed under another root leaves the hold. Read from the ratchet, never
    // the scope table, which may still be catching up with the commit that moved the root. The default judges nothing.
    private val dmScopeOf: suspend (peerId: String) -> String? = { null },
    // Whether this phone has opened this sender's frame under this id, matched on sender and id (`InboundPipeline.openedHere`:
    // a message row of that sender's, or the pipeline's
    // mark of a DM step it committed, which a ctl DM needs since it never writes a row): a pulled copy the router did not
    // admit, whose id custody holds under other bytes and which was never opened here, is a re-seal of a DM whose original
    // we dropped, and is pulled again once the router's dedup window ends ([Worker.heldBack], C-9.6-5). The default says yes.
    private val openedHere: suspend (senderId: String, frameId: String) -> Boolean = { _, _ -> true },
    // The sender's DM root generation (`RatchetSessions.rootGeneration`), read before a delivery and again after it: a copy
    // that may open later whose sender's root moved meanwhile is pulled again at once rather than left waiting for an
    // adoption that already happened ([Worker.waitingOpen], the relay-reroot contract's rule 4). The default never moves.
    private val rootGeneration: (peerId: String) -> Long = { 0L },
    // The held re-seals' restart marks ([ResealMarks], `SettingsKeys.SPOOL_RESEAL_MARKS`): added as a re-seal is held,
    // removed once every relay of its placement took it or it left the hold. The default marks nothing.
    resealMarks: ResealMarks = ResealMarks.None,
    // The root tag of every session held with a set peer (`RatchetSessions.heldRootTags`), null for a classical peer: a held
    // re-seal sealed under a session the set no longer holds leaves the hold (relay-reroot rule 3 by session). The default
    // reads every peer as classical.
    private val heldRootTags: suspend (peerId: String) -> Set<Long>? = { null },
    // The copy count across a restart ([SpoolCopies], the session-set contract §11). The default remembers nothing.
    copyLedger: SpoolCopyLedger = SpoolCopyLedger.None,
    // A set peer's relay unit now: each held session's root tag → its place in the unit (the anchor 0, null outside), or null
    // when the peer exports nothing. What [onUnitMoved] re-ranks the peer's scopes by, with no re-derivation. The default
    // knows none, so a unit move changes nothing.
    private val unitOf: suspend (peerId: String) -> Map<Long, Int?>? = { null },
    // The given DM peers' standing for the subscription plan ([PlanPeers]): who is accepted on its own DM, and who is present
    // only through a group roster. Read with each table; one that throws (its tie key unreadable) keeps the table as it was.
    // The default admits every peer, as a table with no standing to read.
    private val standing: suspend (Set<String>) -> PlanPeers = { PlanPeers() },
    // A monotonic millisecond clock for the `sub` pacer ([SubPacer]), never the wall clock a phone may step.
    private val pace: () -> Long = { System.nanoTime() / NANOS_PER_MS },
    // How many ids each relay's memo of what it was sent holds; a test lowers it.
    private val uploadMemoCap: Int = UploadMemo.CAP,
    // Stamp searches, shared by every relay's worker: the day's found stamps and the searches that came up empty, since
    // a search for (scope, day, bits) comes out the same on each.
    // A test hands its own miner, to count the mines or fail them.
    private val searches: StampSearches = StampSearches(::mineStamp),
) {
    private val workers = ConcurrentHashMap<String, Worker>()
    private val sealCache = SealCache(SEAL_CACHE_MAX)

    // How many of a peer's scopes on each relay a frame or an attachment went into (the session-set contract §11).
    private val copies = SpoolCopies(copyLedger, log)

    // Our own re-seals of DMs, per peer, for the peer's live DM scopes (C-4.4-19, [onReseal]). Here and never on a worker,
    // so every relay of the placement folds and pushes the same set.
    private val reseals = ResealHold()

    // The hold's restart marks and the start pass ([ResealBook]).
    private val resealBook = ResealBook(reseals, resealMarks, log)

    // Completed by the first [reconcile]: the start pass waits on it, so its re-seals find the workers the table runs.
    private val firstReconcile = CompletableDeferred<Unit>()

    // [uploads] in memory, shared by every worker ([OwnUploads]).
    private val ownUploads = OwnUploads(uploads, clock, log)

    // [accountedLedger]'s rows as loaded at start, not yet handed to a worker: spool key → scope id hex → blob ids, oldest
    // first. A worker takes a scope's ids the first time that scope enters its table ([Worker.adoptScopes]), not at load:
    // a table derived before the ratchet roots load lacks the DM scopes, and seeding then would lose them. Guarded by
    // itself.
    private val storedAccounted = HashMap<String, MutableMap<String, List<String>>>()

    @Volatile
    private var accountedLoaded = false

    // Relay host name → the ticket pseudonym that has spent its day's uploads there (`err ticket` `budget`, C-7.6-24).
    // Here rather than on a worker, whose per-dial state goes with every session, so the mark survives a reconnect and
    // a re-presented ticket with the same pseudonym; an accepted files ticket with another pseudonym clears it. Memory
    // only, and never the verdict journal: `SpoolTicketPolicy` would read a stored word as "never present again" and
    // take TURN and casts away from the same ticket. A process restart forgets it, which costs one refused chunk.
    private val spentUploads = ConcurrentHashMap<String, TicketPseudonym>()

    @Volatile
    private var lastPresent: Set<String> = emptySet()

    @Volatile
    private var lastRelays: Set<String> = emptySet()

    @Volatile
    private var session: CoroutineScope? = null

    @Volatile
    private var supervisor: Job? = null

    @Volatile
    private var scopes: List<Scope> = emptyList()

    // The table's peers' standing ([standing]), beside [scopes]: what [SubscriptionPlan] admits and ranks by.
    @Volatile
    private var planPeers: PlanPeers = PlanPeers()

    // The scope ids the last derivation's plan admitted ([SubscriptionPlan.order] over the table): one that gains a member
    // takes a `sub` pass, a reorder alone doesn't.
    @Volatile private var admitted: Set<String> = emptySet()

    /**
     * Serializes [reconcile]: derivations now run on every input event as well as the poll, and two in
     * flight could adopt tables in the wrong order — the older one's `forgetScopesNotIn` dropping the anchors
     * a newer scope had just earned. Events that land while one runs collapse into one queued re-derivation
     * ([tableChanges]), which starts only after the running one and so reads the inputs it may have missed.
     */
    private val reconcileLock = Mutex()

    // Unit moves, merged per peer into one drain under [reconcileLock] ([onUnitMoved]).
    internal val unitMoves = PeerCoalescer(reconcileLock) { rerank(it) }

    // Table events, merged into one queued derivation under [reconcileLock] ([onScopeTableChanged]).
    private val tableChanges = PeerCoalescer(reconcileLock) { reconcile() }

    /** Starts the plane on the mesh session scope. Restart-safe, like the other services under `MeshManager`. */
    fun start(session: CoroutineScope) {
        if (supervisor?.isActive == true) return
        this.session = session
        val failed: (Exception) -> Unit = { log("scope table derivation failed: ${it.javaClass.simpleName}") }
        supervisor =
            session.launch {
                // The first derivation at once, then the poll (#206: a derivation that throws costs its round, never the loop).
                // The first round ends the wait for the first table whatever it came to, so nothing waits on a failed one.
                runRound(failed) { reconcileLock.withLock { reconcile() } }
                firstReconcile.complete(Unit)
                everyRound(RECONCILE_INTERVAL_MS, failed) { reconcileLock.withLock { reconcile() } }
            }
    }

    /**
     * Reads [accountedLedger] once per process, from the first [reconcile], before it adopts a table. A store that fails
     * reads as empty.
     */
    private suspend fun loadAccounted() {
        if (accountedLoaded) return
        val _ = runCatching { accountedLedger.expire(clock()) }
        val stored =
            runCatching { accountedLedger.load(clock()) }.getOrElse { e ->
                log("accounted ledger unreadable: ${e.javaClass.simpleName}")
                emptyMap()
            }
        synchronized(storedAccounted) { stored.forEach { (key, scopes) -> storedAccounted[key] = scopes.toMutableMap() } }
        accountedLoaded = true
    }

    /** Hands [scopeHex]'s stored accounted ids at [spoolKey] to the worker adopting it, once: oldest first, or none. */
    private fun takeStoredAccounted(
        spoolKey: String,
        scopeHex: String,
    ): List<String> = synchronized(storedAccounted) { storedAccounted[spoolKey]?.remove(scopeHex).orEmpty() }

    /** Stops every worker. The session scope's own cancellation stops the supervisor. */
    fun stop() {
        supervisor?.cancel()
        supervisor = null
        workers.values.forEach { it.stop() }
        workers.clear()
        scopes = emptyList()
        session = null
        republishPresence()
        publishRelays(emptySet())
    }

    /**
     * The DM/pair peers a connected spool is currently a **route** to — [spoolRoutePeers] over [status], at the
     * mesh's window (ADR 2026-09.y5f3), read off [ScopeStatus.peerLiveAt] rather than the presence dot's stamp (ADR
     * 2026-11.b9q8). Synchronous and cheap: `AckSync` asks it at a ride's deadline, `ReadSync` before a quick spool
     * push, and `MeshManager` on every change.
     */
    fun presentPeers(
        now: Long,
        lingerMs: Long = presenceLingerMs,
    ): Set<String> = spoolRoutePeers(status(), now, lingerMs)

    /**
     * Pushes [wire] — a frame this device will **not** custody — straight into every non-retiring DM or pair
     * scope shared with [peerId], on every connected spool (§9.4 C-9.4-3, ADR 2026-09.y5f3). The one push
     * on this plane not sourced from custody, and it exists for exactly one frame: a room post's sealed
     * `relay = false` delivery tick, whose custody row per acker aa27 refused. The caller guarantees the
     * **signed** form — `ScopeCrypto.seal` takes the 64-byte signature, so ADR 059's unsigned tick cannot
     * ride here. Returns whether at least one spool accepted it; false leaves the caller its wire.
     */
    suspend fun pushDirect(
        peerId: String,
        env: RelayEnvelope,
        wire: WireEnvelope,
    ): Boolean =
        scopes.filter { it.peerId == peerId && !it.retiring }.let { at ->
            at.isNotEmpty() && workers.values.map { it.pushDirect(at, env, wire) }.any { it }
        }

    /**
     * Pushes our own `groupleave` [env] for [groupId] into the group's current scope on every connected spool, before the
     * caller marks the group left. Leaving purges the group's root, so the next derivation drops its scope, and one that ran
     * before the worker's push round (an acceptance move re-derives at once) left the leave in custody with no scope to
     * ride. Each spool's push runs on the plane's own session, detached from the caller ([firstWithin]): the caller waits at
     * most [GROUP_LEAVE_PUSH_MS] for the first to land, and a push still queued behind a round, or mining a stamp, lands
     * later: each pins its scope's subscription until it has run ([Worker.leavePush]), since a derivation un-marks a dropped
     * scope's. True when a spool took it inside the bound.
     */
    suspend fun pushGroupLeave(
        groupId: String,
        env: RelayEnvelope,
        wire: WireEnvelope,
    ): Boolean =
        scopes.filter { it.groupId == groupId && !it.retiring && !it.pair && it.commonsId == null }.let { at ->
            at.isNotEmpty() && firstWithin(session, GROUP_LEAVE_PUSH_MS, workers.values.map { it.leavePush(at, env, wire) })
        }

    /**
     * Pulls [senderId]'s floor-refused copies again at each relay's next connected round (the relay-reroot contract's rule 4,
     * revisions 13 and 15): a copy the router admitted, that custody did not keep and that failed in a way later state may
     * cure (`openLater`, `InboundPipeline.mayOpenLater`), is accounted in memory only, and [Worker]'s `accepted` set kept it
     * from a second pull for the rest of the connection. The pipeline calls this when it adopts the init such a copy rides,
     * and when its replacement floor ends: each such copy whose frame still waits is un-accounted, released and its scope
     * marked dirty, so the next round lists and pulls it. A copy whose frame opened since (custody's replay) stays accounted.
     */
    fun repullOpenable(senderId: String) {
        for (worker in workers.values) worker.repullOpenable(senderId)
    }

    /**
     * TURN credentials for a call with [peerId] (experimental, docs/VOICE_CALLS.md §2, C-7.6-12): one from each of
     * at most [MAX_TURN_SPOOLS] connected spools that advertised `turn` and would issue one here — the daemon's own
     * gate is any subscription (S-7.6-4), so a spool that has answered the SUB of a live scope shared with the peer,
     * the spools the call would be relayed beside anyway. A spool where this connection holds a ticket that grants TURN
     * (accepted, or on its way) is asked on every call whether or not the peer's scope is there (C-7.6-21), and goes
     * **first**: it is the one a payer's relay is on, and the cap must not crowd it out. A spool whose HELLO gates TURN
     * (bit 0 of `entGates`) with no such ticket here is not asked at all — S-7.6-16 would refuse it, from the per-IP
     * bucket (ADR 2026-10.xkp4); one that leaves bit 0 out is asked as an unticketed spool (C-7.6-30). Asked in
     * parallel, each for at most [TURN_ASK_MS], on the connection directly and never under a worker's round lock: a
     * call is waiting. A refusal or a silence just leaves that spool out.
     */
    suspend fun turnCredentials(peerId: String): List<SpoolReply.Turn> = turnCredentials(peerId) { null }.map { it.reply }

    /**
     * [turnCredentials], each spool that names its TURN servers asked for the entry [pick] ranks best of its list
     * (C-7.6-51), and each credential returned beside that list, in asking order. A spool that names none is asked as
     * before, with no `host`.
     */
    suspend fun turnCredentials(
        peerId: String,
        pick: (List<String>) -> String?,
    ): List<TurnIssue> {
        val replies =
            coroutineScope {
                turnAsks(peerId)
                    .take(MAX_TURN_SPOOLS)
                    .map { (ask, conn) ->
                        async {
                            val host = conn.turnHosts.takeIf { it.isNotEmpty() }?.let(pick)
                            Triple(ask, conn, host) to conn.turnCredential(TURN_ASK_MS, host)
                        }
                    }.awaitAll()
            }
        for ((asked, reply) in replies) logTurn(asked.first, asked.second, asked.third, reply)
        return replies.mapNotNull { (asked, reply) -> (reply as? SpoolReply.Turn)?.let { TurnIssue(it, asked.second.turnHosts) } }
    }

    /**
     * One credential for the TURN server [entry] names (C-7.6-54's next server): from the first spool, in asking order,
     * that would issue a call with [peerId] TURN and lists [entry] in its `turnHosts`, asked for at most [TURN_ASK_MS].
     * Null when none lists it or the one asked gives none.
     */
    suspend fun turnCredentialFor(
        peerId: String,
        entry: String,
    ): TurnIssue? {
        val (ask, conn) = turnAsks(peerId).firstOrNull { (_, conn) -> entry in conn.turnHosts } ?: return null
        val reply = conn.turnCredential(TURN_ASK_MS, entry)
        logTurn(ask, conn, entry, reply)
        return (reply as? SpoolReply.Turn)?.let { TurnIssue(it, conn.turnHosts) }
    }

    // The spools a call with [peerId] would ask for TURN, ticketed first (C-7.6-12, C-7.6-21); a skipped one is logged.
    private fun turnAsks(peerId: String): List<Pair<TurnAsk, SpoolConnection>> {
        val hexes = scopes.filter { it.peerId == peerId && !it.retiring }.map { it.idHex }
        val asks = workers.values.mapNotNull { it.turnAsk(hexes) }
        asks.filter { it.connection == null }.forEach { log("${it.host}: TURN ask skipped, no ticket (ent)") }
        return asks
            .mapNotNull { ask -> ask.connection?.let { ask to it } }
            .sortedByDescending { it.first.ticketed }
    }

    // A TURN ask's line: the spool's host, and the server it named by its slot in that spool's list, never by its own.
    private fun logTurn(
        ask: TurnAsk,
        conn: SpoolConnection,
        named: String?,
        reply: SpoolReply,
    ) {
        val slot = named?.let { " for slot ${conn.turnHosts.indexOf(it) + 1} of ${conn.turnHosts.size}" }.orEmpty()
        log("${ask.host}: TURN ask${if (ask.ticketed) " (ticketed)" else ""}$slot: ${describeTurn(reply)}")
    }

    /** The TURN servers this phone would measure now (C-7.6-52): [SpoolStatus.turnHosts] where [SpoolStatus.turnForUs]. */
    fun turnHosts(): List<String> = workers.values.flatMap { it.measuredTurnHosts() }.distinct()

    @Volatile
    private var lastTurnHosts: List<String> = emptyList()

    /** Fires [onTurnHosts] when [turnHosts] differs from what was last published. */
    @Synchronized
    private fun publishTurnHosts() {
        val current = turnHosts()
        if (current == lastTurnHosts) return
        lastTurnHosts = current
        onTurnHosts(current)
    }

    /**
     * Whether a cast to [peerId] would leave through at least one connected spool (experimental,
     * docs/VOICE_CALLS.md §2.7): one whose hello advertised `cast`, that has answered the SUB of the peer's current
     * DM scope, and — where its HELLO gates casts — where this phone holds a cast ticket or the peer does ([peerTicketed], from
     * its walkie signal). Lock-free and synchronous, so the walkie can ask before it seals and spends a ratchet step.
     */
    fun canCast(
        peerId: String,
        peerTicketed: Boolean,
    ): Boolean = castScopes(peerId).any { scope -> workers.values.any { it.canCast(scope, peerTicketed) } }

    /**
     * Whether every connected spool that carries our DM scope with [peerId] would refuse our upload of an attachment of
     * [size] bytes — the direct link's bulk trigger (`docs/DIRECT_LINKS.md` L-7-7): no attachments there, over its
     * attachment budget, our uploads locked or spent (C-7.6-24), or over the ticket's chunk limit (C-7.6-32). False while
     * no connected spool carries the scope at all: then the DM itself has no spool, which the demand's tick wait covers.
     * Lock-free, like [canCast].
     */
    fun refusesUpload(
        peerId: String,
        size: Int,
    ): Boolean {
        val carrying = castScopes(peerId).flatMap { scope -> workers.values.filter { it.carries(scope) }.map { it to scope } }
        return carrying.isNotEmpty() && carrying.none { (worker, scope) -> worker.takesUpload(scope, size) }
    }

    /**
     * Whether a cast to [peerId] would reach it (docs/VOICE_CALLS.md §2.7, C-3.11-8's notice): [canCast] on a spool the
     * peer's own recent traffic reached within [lingerMs] (its `peerSeenAt`, as `spoolPresentPeers` reads it). A spool
     * fans a cast out only to the scope's live subscribers, so one the peer was never seen on carries it to nobody we
     * know of. What the call screen labels a relay path by; never a gate on the cast itself, since a quiet subscriber
     * leaves no evidence.
     */
    fun castCovers(
        peerId: String,
        peerTicketed: Boolean,
        lingerMs: Long = PRESENCE_LINGER_MS,
    ): Boolean {
        val now = clock()
        return castScopes(peerId).any { scope ->
            workers.values.any { it.canCast(scope, peerTicketed) && it.peerSeenWithin(scope, now, lingerMs) }
        }
    }

    /**
     * Whether this phone holds a cast ticket on some connected spool that fans out casts — what its walkie signal
     * tells the peer, so a free phone knows its casts will be carried there.
     */
    fun castTicketed(): Boolean = workers.values.any { it.castTicketed() }

    /**
     * Casts one signed frame to [peerId] through every connected spool that would carry it (docs/VOICE_CALLS.md §2.7)
     * and returns how many spools took it. Sealed once per scope: the same frame cast to two spools is the same bytes, and
     * the peer's router drops the second copy by frame id. A set peer's every live scope takes it ([castScopes]). The frame
     * must be in the cast set, outward. Never under a worker's round lock and never a request: a walkie chunk is live or
     * lost, and a heal round must not hold one back.
     */
    suspend fun cast(
        peerId: String,
        peerTicketed: Boolean,
        env: RelayEnvelope,
        sig: ByteArray,
        signed: ByteArray,
    ): Int {
        val me = selfId()
        val took = HashSet<String>()
        for (scope in castScopes(peerId).filter { ScopeFrames.castEligible(env, me, it, inbound = false) }) {
            val data = ScopeFrames.sealCast(scope, sig, signed)
            workers.values.forEach { if (it.castOut(scope, data, peerTicketed)) took += it.url }
        }
        return took.size
    }

    /** The peer's live DM scopes a cast, a sig or an upload check rides, unit first ([RelayRank.liveDmScopes]). */
    private fun castScopes(peerId: String): List<Scope> = RelayRank.liveDmScopes(scopes, peerId)

    /**
     * Whether a group mesh call's frame of [groupId]'s could be cast now (ADR 2026-12.f92p): group casts are on, and
     * some connected spool advertised `cast`, has answered the SUB of the group's current scope, and — where its HELLO
     * gates casts — sees this phone holding a cast ticket there, or [unlocked]: a member of the call said in its HERE
     * that it holds one (C-7.7-9), or the frame is a [beacon]. A HERE or LEAVE goes past the ticket gate (the amendment of
     * 2026-12-05, #380): the spool carries it while some subscriber of the scope holds a ticket there and drops it
     * silently otherwise, so a call started by a member without one still reaches a remote member who holds one. Lock-free
     * and synchronous, like [canCast], so the call can ask before it seals.
     */
    fun canCastGroup(
        groupId: String,
        unlocked: Boolean,
        beacon: Boolean = false,
    ): Boolean {
        if (!groupCasts) return false
        val scope = groupCastScope(groupId) ?: return false
        return workers.values.any { it.canCast(scope, unlocked || beacon) }
    }

    /**
     * Why [groupId]'s call chunks would or would not cross the spools now, [unlocked] as [canCastGroup] takes it: the
     * best of what each connected spool hosting the group's current scope says ([GroupCastReach]), for the call screen
     * to say when a spool is why members out of range hear nothing (C-3.15-21). [GroupCastReach.NONE] with group casts
     * off or no such scope. Lock-free and synchronous, like [canCastGroup].
     */
    fun groupCastReach(
        groupId: String,
        unlocked: Boolean,
    ): GroupCastReach {
        if (!groupCasts) return GroupCastReach.NONE
        val scope = groupCastScope(groupId) ?: return GroupCastReach.NONE
        return workers.values.minOfOrNull { it.castReach(scope, unlocked) } ?: GroupCastReach.NONE
    }

    /**
     * Casts one signed group call frame of [groupId]'s into the group's current scope through every connected spool
     * that would carry it ([canCastGroup]), and returns how many took it. [cast]'s rules otherwise: sealed once, never
     * under a round lock, never a request. Only this phone's own `gcall` or `gtalk`, addressed to nobody (the cast set's
     * group arm, outward). A `gcall` is a beacon, read off the frame rather than the caller: the cast set admits only a
     * HERE or a LEAVE of that type, so it passes the ticket gate as [canCastGroup] says, and a `gtalk` needs [unlocked].
     */
    suspend fun castGroup(
        groupId: String,
        unlocked: Boolean,
        env: RelayEnvelope,
        sig: ByteArray,
        signed: ByteArray,
    ): Int {
        if (!groupCasts) return 0
        val scope = groupCastScope(groupId) ?: return 0
        if (!ScopeFrames.castEligible(env, selfId(), scope, inbound = false, groupCasts = true)) return 0
        val data = ScopeFrames.sealCast(scope, sig, signed)
        val vouched = unlocked || env.type == FrameType.GROUP_CALL
        return workers.values.count { it.castOut(scope, data, vouched) }
    }

    /** The group's current scope, the one its call's casts ride: never a retiring one, a pair scope or a commons. */
    private fun groupCastScope(groupId: String): Scope? =
        scopes.firstOrNull { it.groupId == groupId && !it.retiring && !it.pair && it.commonsId == null }

    /**
     * Sends one signed frame of [conversationId]'s as a sig through every connected spool that would carry it (§7.8) and
     * returns how many took it: one whose hello advertised `sig` and that has answered the SUB of the conversation's
     * current scope (C-7.8-9, C-7.8-10). Sealed once, for [cast]'s reason; the receiver keeps the first copy by frame id
     * (C-7.8-15). The frame must be in the signal set, outward (C-7.8-13), and no ticket enters into it (S-7.8-4). Never
     * under a worker's round lock and never a request: a typing cue is live or lost.
     */
    suspend fun sig(
        conversationId: String,
        env: RelayEnvelope,
        sig: ByteArray,
        signed: ByteArray,
    ): Int {
        val me = selfId()
        val took = HashSet<String>()
        for (scope in sigScopes(conversationId).filter { ScopeFrames.sigEligible(env, me, it, inbound = false) }) {
            val data = ScopeFrames.sealSig(scope, sig, signed)
            for (worker in workers.values) {
                val ahead = worker.queuedBytes()
                val sent = worker.sigOut(scope, data)
                if (sent) took += worker.url
                // A link's signal is live and on a clock (the offer's answer wait): each spool's take, and the bytes it
                // had queued ahead of it, which on a slow uplink is where the seconds go. Typing cues are left out.
                if (env.type == FrameType.LINK) {
                    val word = if (sent) "sent" else "not sent"
                    log("${SpoolUrl.host(worker.url)}: sig link ${env.id.take(LOG_HASH_CHARS)} ${data.size}B $word, ${ahead}B queued ahead")
                }
            }
        }
        return took.size
    }

    /**
     * Whether a sig of [conversationId]'s would leave through at least one connected spool now: one whose hello
     * advertised sigs and that has answered the SUB of the conversation's current scope (C-7.8-9, C-7.8-10). What a
     * direct link asks before it seals a signal (C-7.8-17): no such spool, no attempt. Lock-free, like [canCast].
     */
    fun canSig(conversationId: String): Boolean = sigScopes(conversationId).any { scope -> workers.values.any { it.canSig(scope) } }

    /**
     * The bytes queued on the busiest socket among the connected spools a sig of [conversationId]'s would leave through
     * ([canSig]'s), or null with none: what a live signal waits behind, and past `SpoolConnection.CAST_QUEUE_LIMIT` is
     * refused by. For the field log.
     */
    fun sigQueuedAhead(conversationId: String): Long? {
        val targets = sigScopes(conversationId)
        return workers.values.filter { worker -> targets.any { worker.canSig(it) } }.maxOfOrNull { it.queuedBytes() }
    }

    /**
     * The scopes a sig of [conversationId]'s rides: the DM peer's live scopes ([castScopes], every session's for a set peer,
     * revision 107) or the group's current one, never a retiring one, a pair scope or a commons (C-7.8-13). A DM's
     * conversation id is its peer's node id, which no group id can equal.
     */
    private fun sigScopes(conversationId: String): List<Scope> = RelayRank.sigScopes(scopes, conversationId)

    /**
     * The credential-free STUN URIs every connected spool advertised in its HELLO (C-7.6-20), in worker order and
     * without repeats. Not capped here: the call picks from these and what its TURN servers reduce to
     * (`call/StunServers`). Lock-free and synchronous — the hellos are already in memory.
     */
    fun stunUrls(): List<String> = workers.values.flatMap { it.stunUrls() }.distinct()

    /** Whether some connected spool would answer this phone's `turnreq` now ([SpoolStatus.turnForUs]). Lock-free. */
    fun turnAvailable(): Boolean = workers.values.any { it.turnForUs() }

    private fun describeTurn(reply: SpoolReply): String =
        when (reply) {
            is SpoolReply.Turn -> "credential, ${reply.urls.size} url(s)"
            is SpoolReply.Failed -> "refused ${reply.code}${reply.msg?.let { "/$it" }.orEmpty()}"
            else -> "no answer"
        }

    /** Fires [onRelaysChanged] when the worker set differs from what was last published. */
    @Synchronized
    private fun publishRelays(current: Set<String>) {
        if (current == lastRelays) return
        lastRelays = current
        onRelaysChanged(current)
    }

    /** Fires [onPresenceChanged] when the present set differs from what was last published. */
    @Synchronized
    private fun republishPresence() {
        val current = if (workers.isEmpty()) emptySet() else presentPeers(clock())
        if (current == lastPresent) return
        lastPresent = current
        onPresenceChanged(current)
    }

    /**
     * [frame] is our re-seal of a DM to [peerId], with the DM's id and new bytes (`MeshManager.reseal`: a race-loss or keep
     * re-seal, a reset's, or its second pass). Custody keeps the original under the id (ADR 2026-10.dmgw), so the re-seal
     * is held here instead and counts as held in [peerId]'s live DM scopes until its `sentAt + ttlMs` (C-4.4-19): folded
     * into their digest, pushed when a listing lacks it, at the next connected round of every relay that carries them, and
     * accounted at each push. A newer re-seal of the same id replaces it; the DM's ack ends it.
     *
     * [scopeHex] is the DM scope the root [frame] was sealed under derives, read by the caller right after the seal: the
     * one scope it rides. Not the live scope of the table now, which may predate the commit that moved the root; a scope
     * the table has not derived yet takes the re-seal once it does, and a root the session moves past ends it.
     *
     * One pass's re-seals come together, so their restart marks ([resealMarks]) go down in one write, under the same lock
     * as the puts, before any worker can push them. Nothing is held while no relay is configured (the plane is off), and
     * those ids' marks go: no round would ever push or drop them, and every start would re-seal them again (the relay-reroot
     * contract, revision 8). One made while a relay is configured but none is connected yet, before the first reconcile or
     * while paused, is held and marked, and pushed at the next connected round. A re-seal whose root exports no scope (an
     * unconfirmed init, a restored phone's own reset) is not held either.
     *
     * The start-pass record is written here, once the re-seal is held: a held id the start pass handed out
     * ([ResealBook.hold], consumed) is recorded as re-sealed at start, and every other held id is owed its own start re-seal
     * again. A start-pass id this pass could not hold loses its mark, so no later start re-seals it in a loop.
     */
    suspend fun onReseal(
        peerId: String,
        frames: List<Resealed>,
    ) {
        // Revision 201: while the peer's refund floor runs, every re-seal sealed under the floor debt's owed session is
        // recorded at seal time, its id and signature, whatever path sealed it; a recorded copy, held or carried by custody,
        // takes the owed scope's place and the one push past the cap.
        copies.recordReseals(
            peerId,
            frames.mapNotNull { r ->
                r.sessionTag?.let { SpoolCopies.Record(SpoolCopies.key(r.frame.envelope, peerId), hex(r.frame.sig), it) }
            },
            clock(),
        )
        copies.grantOwedAndFlush(scopes)
        if (urls().isEmpty()) {
            resealBook.unmark(frames.map { it.frame.envelope.id })
            return
        }
        val ttl = scopes.firstOrNull { liveDmScopeOf(it, peerId) }?.bounds?.ttlMs ?: ScopeRegistry.DEFAULT_TTL_MS
        val held = resealBook.hold(peerId, frames, ttl, clock())
        if (held.isEmpty()) return
        val hexes = scopes.filter { it.peerId == peerId }.map { it.idHex }
        workers.values.forEach { worker -> hexes.forEach(worker::markDirty) }
    }

    /**
     * A §6 re-seal run toward [peerId] has begun, started by one of revision 127's three causes: a heard loss, whose
     * new session's root tag is [lossSessionTag], our own confirmed declaration, whose declared session's root tag it
     * is (revision 163), or the 48 h retry (null tag). Nothing else calls this. The copy count refunds the pushes of
     * every frame kept for the peer, once per peer per [SpoolCopies.REFUND_FLOOR_MS], so the run's new signatures reach
     * the scopes the earlier ones spent. A refund that names a session also owes one place for that session's scope
     * (revisions 120 and 163), granted once the table holds that scope ([SpoolCopies.grantOwed]). Persisted at once. A
     * peer the table holds no DM scope for (a stranger, a peer in `blockedNodeIds`) refunds nothing and spends no
     * floor. Waits for the first table derivation, so a run that starts before it is judged against the derived table.
     * True when the outcome is final (refunded, inside the floor, or no DM scope); false while the plane hasn't started, or
     * for a run inside the floor past its grants (revision 206), when the caller leaves the refund pending for the next run.
     */
    suspend fun onResealRun(
        peerId: String,
        lossSessionTag: Long?,
        // When the refund was recorded, on our clock, or null when not known.
        recordedAt: Long? = null,
    ): Boolean {
        // After the first derivation, every outcome is final; before the plane starts, or past a bounded wait for its first
        // table, there is no table to judge by and the refund stays pending.
        if (session == null || withTimeoutOrNull(FIRST_TABLE_WAIT_MS) { firstReconcile.await() } == null) return false
        val outcome = copies.judgeRun(peerId, lossSessionTag, recordedAt, clock(), scopes) { heldRootTags(peerId) }
        if (outcome != SpoolCopies.RunOutcome.REFUNDED) return outcome == SpoolCopies.RunOutcome.FINAL
        val hexes = scopes.filter { it.peerId == peerId }.map { it.idHex }
        workers.values.forEach { worker -> hexes.forEach(worker::markDirty) }
        return true
    }

    /**
     * Whether a pending refund cause toward [peerId] is due at the floor's end (the session-set contract §11, revision 207):
     * the plane runs and has derived its table, a relay is carried, the table holds a DM scope of the peer, and the peer's
     * last refund's floor has ended. The 60 s pass then takes the cause as a refund itself (`InboundPipeline.takeRefund`).
     */
    suspend fun floorEndRefundDue(peerId: String): Boolean {
        if (session == null || !firstReconcile.isCompleted || urls().isEmpty()) return false
        if (scopes.none { liveDmScopeOf(it, peerId) }) return false
        copies.load(clock())
        return copies.refundFloorEnded(peerId, clock())
    }

    /**
     * Whether every relay worker is idle ([Worker.idle]): after [onCustodyChanged] marks every scope, true only once a round
     * over all of them has run to its end with nothing marked since. For the lab scenarios.
     */
    @VisibleForTesting
    fun relaysIdle(): Boolean = workers.values.all { it.idle() }

    /** [countKey]'s copy count on every relay ([SpoolCopies.countOf]), for the lab scenarios. */
    @VisibleForTesting
    fun copyCountOf(countKey: String): List<SpoolCopies.EntryView> = copies.countOf(countKey)

    /** The ids marked for a re-seal at start ([resealMarks]), for the tests and the debug bridge. */
    suspend fun markedReseals(): Set<String> = resealBook.marked()

    /**
     * The start pass's ids (spec C-4.4-19's restart marks): once per process, after the first table is derived, the marked
     * ids this process does not hold and no earlier start has re-sealed ([ResealBook.takeStart]). A mark costs at most one
     * start re-seal per re-seal it stands for, whatever a relay does with the push. Empty on every later call: a pause and
     * resume is no restart.
     */
    suspend fun takeStartReseals(): Set<String> {
        if (!resealBook.claimStartPass()) return emptySet()
        firstReconcile.await()
        return resealBook.takeStart()
    }

    /** Unmarks [ids], which the start pass found acked, gone or past their TTL; they leave the start pass too. */
    suspend fun unmarkReseals(ids: Collection<String>) = resealBook.unmark(ids)

    /**
     * Ends the start pass ([takeStartReseals]): every id it handed out that no [onReseal] held (its re-seal could not be
     * made) leaves it and loses its mark, so a later re-seal of that id in this process is its own, owed its own start
     * re-seal, and no start re-seals it in a loop.
     */
    suspend fun endStartPass() = resealBook.endStartPass()

    /** [url] took [frame], our held re-seal to [peerId], into [scope]; [ResealBook.pushed] over every worker's places for the peer. */
    private fun resealPushed(
        peerId: String,
        frame: CarriedFrame,
        url: String,
        scope: Scope,
    ) = resealBook.pushed(peerId, frame, ResealHold.MarkPlace(url, scope.idHex, scope.set), placesOf(peerId))

    // Every worker's places for a held re-seal to [peerId] ([Worker.markPlaces]).
    private fun placesOf(peerId: String) = workers.values.flatMapTo(HashSet()) { it.markPlaces(peerId) }

    /** Unmarks the ids no longer owed a restart re-seal ([ResealBook.flush]). */
    private suspend fun flushReseals() = resealBook.flush(::placesOf)

    /** Whether [scope] is [peerId]'s live DM scope, the one a held re-seal rides: never retiring, a pair scope or a commons. */
    private fun liveDmScopeOf(
        scope: Scope,
        peerId: String,
    ): Boolean = scope.peerId == peerId && !scope.retiring && !scope.pair && scope.commonsId == null

    /** How many re-seals are held, every peer together, for the debug bridge and the tests. */
    fun heldReseals(): Int = reseals.count()

    /**
     * Local custody changed (we originated or carried a frame): wake every worker so an eligible frame is
     * pushed now rather than at the next tick. Cheap and idempotent — the heal loop re-derives the diff.
     */
    fun onCustodyChanged() {
        workers.values.forEach { it.markAllDirty() }
    }

    /**
     * The validated default network became a different network: every worker that is not connected dials
     * again now instead of sitting out the rest of a backoff earned against the old route — leaving a
     * Wi-Fi that swallowed the socket recovers in a second, not at the 60 s ceiling. A worker with a live
     * session is left alone; if the old route died under it, the socket's own ping notices and the
     * ordinary reconnect runs on the new one. Never fired for the same network re-validating, and never a
     * reason to bypass a spool's `Retry-After` (see [Worker.runLoop]).
     */
    fun onRouteChanged() {
        workers.values.forEach { it.redialNow() }
    }

    fun status(): List<SpoolStatus> {
        val current = scopes
        return workers.values.map { it.status(current) }
    }

    /**
     * A scope-table input landed: re-derive the table now instead of on the [RECONCILE_INTERVAL_MS] poll,
     * so a freshly pasted invite is subscribed while the user is still looking at it and a session that
     * just confirmed finds its scope at once. Every input with an event calls this (ADR 2026-09.dcah): a
     * DM session confirmed, replaced or forgotten (`RatchetSessions.rootChanges`), a pair peer named,
     * evicted, lapsed or pinned (`IntroSync.onPairsChanged`), a group root minted or adopted, a commons
     * joined or left, and the relay list edited (`MeshController.refreshRelays`). Cheap and idempotent: an
     * unchanged table wakes nobody, so a spurious call costs the derivation and nothing else.
     */
    fun onScopeTableChanged() {
        // One queued derivation absorbs every event that lands before it starts; it clears its mark as it takes the lock, so
        // an event during its run queues the next one rather than being lost, and one cancelled before it ran queues none.
        tableChanges.offer(TABLE_EVENT, session ?: return)
    }

    /**
     * We wrote a DM to [peerId], which puts it in the plan's units tier (the session-set contract §11, revision 134: written
     * to on its own DM thread). Re-derives only for a peer the standing doesn't admit yet and whose DM scope the table
     * holds, so a conversation costs one derivation, not one per message; a peer with no scope yet (our init unanswered)
     * is admitted by the derivation its session's confirmation runs.
     */
    fun onDmAuthored(peerId: String) {
        val holds = scopes.any { it.peerId == peerId && !it.pair && it.commonsId == null }
        if (holds && planPeers.accepted?.contains(peerId) == false) onScopeTableChanged()
    }

    /**
     * A set peer's relay unit moved with its scopes unchanged (`RatchetSessions.unitMoves`, the session-set contract §11):
     * only the ranks move, which say which scope takes the peer's own frames and where a cast goes first. Acted on only for
     * a peer whose scopes the table already holds, so a stranger's or an unaccepted peer's flips cost nothing, and then
     * without re-deriving the table: the peer's scopes are re-ranked in place and marked for the next round. An add or a drop
     * comes as a root change, which re-derives, and so does a peer's first confirmed session; a later session's confirm that
     * leaves the scopes as they were comes here, with the unit it moved.
     */
    fun onUnitMoved(peerId: String) {
        val host = session ?: return
        if (holdsSetScopesFor(peerId)) unitMoves.offer(peerId, host)
    }

    /** [onUnitMoved]'s drain, under [reconcileLock]: each pending peer's unit read once, every moved scope marked once. */
    private suspend fun rerank(peers: Set<String>) {
        val (table, moved) = RelayRank.rerankAll(scopes, peers) { runCatchingUnlessCancelled { unitOf(it) }.getOrNull() }
        if (moved.isEmpty()) return
        scopes = table
        log("unit moved for ${peers.size} peer(s): ${moved.size} scope(s) re-ranked")
        workers.values.forEach { worker -> moved.forEach(worker::markDirty) }
    }

    /** Whether the table holds a set scope of [peerId]'s: the peers a unit move concerns. */
    fun holdsSetScopesFor(peerId: String): Boolean = scopes.any { it.peerId == peerId && it.set }

    /** Each scope's place in its peer's relay unit, for the tests. */
    internal fun unitRanks(): Map<String, Int?> = scopes.filter { it.set }.associate { it.idHex to it.rank?.unit }

    /**
     * Derives the scope table, then runs a worker per relay it needs — the [urls] base and every scope's own relays
     * ([Scope.spools]) — and stops the ones no longer needed.
     */
    private suspend fun reconcile() {
        val host = session ?: return
        // The ledgers load here, under [reconcileLock], so whichever reconcile runs first reads them before it adopts a
        // table. An event's reconcile ([onScopeTableChanged], the ratchet roots loading at startup) used to beat the
        // supervisor's load, and a scope adopted then never took its stored accounted ids (#366).
        ownUploads.load()
        loadAccounted()
        copies.loadAndExpire(clock())
        // First, before any early return: with the relays off nothing below runs, and an expired upload row still names
        // a scope and when we relayed into it (removal removes, ADR 2026-09.adgd).
        ownUploads.expire()
        val _ = runCatching { accountedLedger.expire(clock()) }
        val base = urls().toSet()
        val table = if (base.isEmpty()) emptyList() else registry.scopes(clock())
        val stood = standing(table.mapNotNullTo(HashSet()) { scope -> scope.peerId?.takeIf { scope.commonsId == null } })
        val wanted = base + table.flatMap { it.spools.orEmpty() }
        workers.keys.filterNot { it in wanted }.forEach { workers.remove(it)?.stop() }
        // A removed worker's stop() cancels its session before the teardown's republish, and with the relays
        // switched off no round is left to run one: withdraw the cover the removed spools gave here (#196).
        republishPresence()
        publishRelays(wanted)
        if (wanted.isEmpty()) {
            scopes = emptyList()
            firstReconcile.complete(Unit)
            return
        }
        scopes = table
        // A standing that moved (a peer accepted, `blockedNodeIds`, a group left) can admit a scope with none added or
        // dropped: the workers take a `sub` pass when the admitted set gains one, or it waits for the next timed round.
        // A reorder (a roster peer's group posting) wakes nobody.
        val nowAdmitted = SubscriptionPlan.order(table, stood).mapTo(HashSet()) { it.idHex }
        val planMoved = !admitted.containsAll(nowAdmitted)
        admitted = nowAdmitted
        planPeers = stood
        metrics.onSpoolTableDerived()
        copies.grantOwedAndFlush(table)
        // Only a scope this process saw derived and then saw leave takes its rows: a table derived before the ratchet
        // roots load (with no DM scope, or none at all) must not forget the uploads of scopes it simply lacks yet, or the
        // next round would read our own re-pulls as presence again. Rows of a scope removed while the app was down go
        // with their expiry ([OwnUploads.expire]), as do those of a table that goes empty: an empty one is as likely a
        // derivation that has not seen the roots as the last contact gone.
        if (table.isNotEmpty()) ownUploads.prune(table.mapTo(mutableSetOf()) { it.idHex })
        wanted.forEach { url ->
            val worker = workers.computeIfAbsent(url) { Worker(it) }
            val changed = worker.adoptScopes(scopes, forgetOnDisk = table.isNotEmpty())
            worker.ensureRunning(host)
            // Only a changed table wakes the heal loop — a scope that appeared needs its SUB now. An
            // unchanged one used to wake every worker on every reconcile regardless, and each wake ran a
            // full custody round per scope: four times the 60 s tick, idle or converged, for nothing.
            if (changed || planMoved) worker.wake()
        }
        firstReconcile.complete(Unit)
    }

    /** Every custody frame that may ride [scope], keyed by the blob id it deterministically seals to. */
    private suspend fun held(
        scope: Scope,
        frames: List<CarriedFrame>,
        // Frames held for this scope that custody does not keep (our `pqkeys` wrapper, our held re-seals): each push of
        // one is accounted ([Held.accountOnPush]). Listed after [frames], so one whose bytes custody also holds keeps this flag.
        extra: List<CarriedFrame> = emptyList(),
    ): Map<String, Held> {
        val me = selfId()
        return (frames.map { it to false } + extra.map { it to true })
            .filter { (carried, _) ->
                // The one asymmetric rule (§7.4): a commons takes anyone's profile in, but only our own out.
                if (scope.commonsId != null) {
                    ScopeFrames.pushableToCommons(carried.envelope, me, scope.id)
                } else {
                    ScopeFrames.eligibleFor(carried.envelope, me, scope)
                }
            }.associate { (carried, accountOnPush) ->
                val blobId = sealCache.get(scope, carried)
                hex(blobId) to Held(blobId, carried, accountOnPush)
            }
    }

    /**
     * A local frame together with its sealed form for one scope. [accountOnPush] marks one custody does not keep — our
     * `pqkeys` wrapper (C-4.4-17) or a held re-seal (C-4.4-19) — which each push accounts (§9.6), so once it is no longer
     * held the spool's copy folds as accounted and is never pulled back.
     */
    private class Held(
        val blobId: ByteArray,
        val carried: CarriedFrame,
        val accountOnPush: Boolean = false,
    )

    /** A [Held] frame sealed again for its push (the seal is deterministic; the cache keeps only the id, revision 109). */
    private class Sealing(
        val held: Held,
        val blob: ByteArray,
    )

    /** A blob delivered on this connection whose frame custody kept: the frame's id, and the ledger expiry it earned. */
    private class Custodied(
        val envelopeId: String,
        val persistUntil: Long?,
    )

    /** What a pull round did: the ids the spool no longer had, and how many blobs the mesh door took. */
    private class Pulled(
        val gone: Set<String>,
        val accepted: Int,
    )

    /** An attachment a round passed by without a round trip, and how much of a later look it still owes. */
    private enum class LocalPass(
        val owed: Int,
    ) {
        /** Our own screening refused it (#109): settled, owed nothing. */
        REFUSED(0),

        /** The radios still carry it (§9.5's push-half deferral): owed a look once that lapses. */
        DEFERRED(1),

        /**
         * Ours, in a DM whose recipient provably holds the bytes over a short-range radio (C-9.5-6's exception, ADR
         * 2026-10.vy27): settled, owed nothing, and never pushed. Settled outside the timed recheck, which looks for
         * an eviction a photo never uploaded cannot have, so it is proved once per scope per connection (#369).
         */
        PROVED(0),

        /**
         * Ours to push, on a connection that may not take this phone's uploads (C-7.6-24): settled, owed nothing, and
         * looked at again only when a files ticket is accepted here or the connection is replaced.
         */
        LOCKED(0),

        /**
         * Ours to push, but larger than this connection's files ticket lets one attachment be (`am`, C-7.6-32), or the
         * spool already said so (`size`): settled, owed nothing, never `aput`. Looked at again when a files ticket is
         * accepted here, whose `am` may differ, or the connection is replaced. Uploads stay open for the rest.
         */
        TOO_LARGE(0),

        /** Someone else's commons attachment that landed since the room's rows were read: nothing left to push or fetch. */
        LANDED(0),
    }

    /**
     * One spool: its connection, its per-scope digest anchors, and its own invalid set — §9.3 is
     * explicitly per-spool, so a garbage blob at one spool cannot poison the others.
     */
    @Suppress("TooManyFunctions", "LargeClass") // one small method per protocol step; the §7.4 door sits beside the §9.4 one on purpose
    private inner class Worker(
        val url: String,
    ) {
        private val spoolDigests = ConcurrentHashMap<String, Long>()
        private val spoolCounts = ConcurrentHashMap<String, Int>()
        private val localDigests = ConcurrentHashMap<String, Long>()
        private val localCounts = ConcurrentHashMap<String, Int>()
        private val invalid = ConcurrentHashMap<String, LinkedHashSet<String>>()
        private val accepted = ConcurrentHashMap<String, LinkedHashSet<String>>()

        // The blobs delivered on this connection whose frame custody kept, per scope, oldest first (#366). Custody ages
        // such a frame out at 24 h while the spool lists it to 48 h, and [accepted] keeps the round from pulling it
        // again, so C-9.6-1 never meets it: [accountAgedOut] accounts it once custody no longer holds it. Guarded by
        // itself, bounded like [accepted], and pruned and cleared with it.
        private val custodied = HashMap<String, LinkedHashMap<String, Custodied>>()

        // A copy the router did not admit, whose id custody holds under other bytes and no message row answers: a peer's
        // re-seal of a DM whose original we dropped, pulled while our router still dedups the id (C-9.6-5), per
        // scope: blob id hex → when it may be pulled again, past [SeenSet.DEFAULT_TTL_MS] and a round. Released rather than
        // settled, so neither [accepted] nor §9.6 keeps it out; one retry, and a copy still not admitted then is accounted.
        // Survives a reconnect (a fresh connection inside the window would only meet the same dedup), bounded like
        // [custodied], pruned with the scope. Guarded by itself.
        private val heldBack = HashMap<String, LinkedHashMap<String, Long>>()

        // Of [heldBack]'s ids, those held back untested ([Bridged.UNTESTED]), per scope: due only once the dedup window has
        // passed and the seen-copy queue has room ([seenCopyRoom]). Guarded by [heldBack], kept and pruned with it.
        private val untestedHeld = HashMap<String, MutableSet<String>>()

        // The accounted copies whose frame may still open here (`openLater`, the relay-reroot contract's rule 4), per scope:
        // blob id hex → (envelope id, sender). Accounted in memory, as before, so the fold counts them, and handed back to the
        // round by [repullOpenable] once the sender's init is adopted or its floor ends. Bounded like [heldBack], oldest
        // first, pruned with the scope and the listing. Guarded by itself.
        private val waitingOpen = HashMap<String, LinkedHashMap<String, Pair<String, String>>>()

        // The blobs [repullOpenable] has already handed back once, per scope (C-9.6-6's "pulled once more"): such a copy that
        // fails again is accounted for good and never waits again, however many inits its sender gets adopted (one a minute
        // at most). Bounded like [waitingOpen], oldest first, pruned with the scope and the listing. Guarded by [waitingOpen].
        private val rePulled = HashMap<String, LinkedHashSet<String>>()

        // §9.6's accounted set, per scope: blob id hex → its digest contribution. Holds the fold value
        // rather than the id so a round costs no hex round-trip and a prune is a key removal. Unlike
        // [accepted] this SURVIVES a reconnect — that is the whole point of it (ADR 062) — and, for a DM or pair scope, a
        // restart too, through [accountedLedger] (ADR 2026-11.p76f).
        private val accounted = ConcurrentHashMap<String, LinkedHashMap<String, Long>>()

        // [accountedLedger]'s view of [accounted] for this spool: the ids written to (or queued for) the disk, per scope,
        // so a prune or an eviction deletes only what is there; and the changes not yet written, in order. Both guarded
        // by [accounted]. A change is queued where the set changes and written by [flushAccounted] after the delivery that
        // made it, at the end of a round, an event or a direct push: never before `deliver` returns, and one transaction
        // a round rather than one a blob. A write lost to a crash costs what the in-memory set always did, one re-pull.
        private val spoolKey = SpoolAccountedLedger.spoolKey(url)

        // This relay's view of the copy count (the session-set contract §11).
        private val counts = ScopeCopyCount(copies, spoolKey, clock) { boundsFor(it).ttlMs }
        private val onDisk = HashMap<String, HashSet<String>>()
        private val diskOps = ArrayList<SpoolAccountedLedger.Op>()
        private val diskWrite = Mutex()
        private val stamps = ConcurrentHashMap<String, PowStamp>()

        // The scopes this spool has asked a stamp for (`err pow` on a request that carried none) and not yet
        // taken one for. A spool demands a stamp only for a scope it does not hold (S-6.4-2), so a stamp goes
        // out only after a demand: mining one for every scope on every SUB spent a stamp per scope at each
        // process start and each UTC day, for spools that already held them all (device-observed 2026-10-12).
        private val stampDemanded: MutableSet<String> = ConcurrentHashMap.newKeySet()

        // The scopes whose latest SUB carried a stamp: a SUB's refusal names no request (§7.2), so this is how
        // [handleScopeError] tells a demand from a stamp the spool turned down.
        private val stampedSubs: MutableSet<String> = ConcurrentHashMap.newKeySet()

        // The scopes whose latest SUB went while a stamp demand already stood ([stampDemanded]): only then is that SUB's `pow`
        // a repeat. One sent before the demand is a first, whenever its answer lands.
        private val subSentUnderDemand: MutableSet<String> = ConcurrentHashMap.newKeySet()

        // How fast `sub` records go to this spool ([SubPacer]); kept across connections, each of which fills it again.
        private val subPacer = SubPacer(pace)

        // scopeHex → when (on [pace]'s clock) a `sub` entry the spool refused `rate` may be asked again: the spool's `retryMs`,
        // clamped to 5–60 s (revision 125). A hold, not a park: the scopes ahead of it stand. Survives a reconnect, not a restart.
        private val rateHeldUntil = ConcurrentHashMap<String, Long>()

        // The pass [scheduleSubPass] has waiting, if any, on [pace]'s clock.
        private val subPass = EarliestDeadline()

        // scopeHex → when a SUB for it may be tried again, after the spool refused it (`quota`: the spool
        // is at its `maxScopes`; `pow`: it wants a stamp we could not or would not mine). Without this the
        // refused scope is re-SUBbed every tick for as long as the spool stays full — and a `pow` refusal
        // re-mines 2^26 hashes each time, which is a battery attack that costs the spool one record.
        // Survives a reconnect: the spool's fullness is not our event either.
        private val refusedUntil = ConcurrentHashMap<String, Long>()

        // Scope hex → when its pushes and `aput`s may go again after one was held back for want of a stamp ([heldBack]).
        // Unlike [refusedUntil] it leaves the scope's `sub`. And the scopes a digest read as shed ([StampDemands.onDigest]):
        // their pushes carry a stamp already held, never a new one, until a digest that is no shed.
        private val heldUntil = ConcurrentHashMap<String, Long>()
        private val shedHere: MutableSet<String> = ConcurrentHashMap.newKeySet()

        // §9.5's quarantine, per scope: attachment hash → when it was quarantined. Timed rather than
        // pruned to the listing like [invalid], because presence is discovered by asking, never listed:
        // the entry expires with the scope TTL, which is also when the spool's poisoned copy is gone.
        private val invalidAttachments = ConcurrentHashMap<String, LinkedHashMap<String, Long>>()

        // A commons' bounds as the spool pinned them in its DIGEST (§7.4) — the truth this worker sizes
        // events and dead-on-arrival against, since what the scope table declared was only a guess.
        private val pinnedBounds = ConcurrentHashMap<String, ScopeBounds>()

        // Joined commons this spool showed it does not run ([markStale]): its operator rotated the invite, so the
        // id we derive is an ordinary scope there now. Reported, so the room can say why it went quiet and refuse
        // new posts, and subscribed again only as one probe per connection ([reprobing]) — a SUB on every round
        // would keep a junk scope alive on the operator's relay, and none at all would leave a room locked after
        // the operator fixed a slip (a restart without the room's setting, a reverted invite) until the app restarts.
        // Not in [forgetScopesNotIn]'s list on purpose: leaving [mine] is what being stale does.
        private val staleCommons: MutableSet<String> = ConcurrentHashMap.newKeySet()

        // The stale commons this connection re-subscribes once to look again: filled from [staleCommons] when a
        // hello completes, emptied as each answer comes. Still reported stale meanwhile, so the room does not
        // flicker open; a DIGEST with the HELLO's pinned bounds clears the verdict, a probe echo renews it.
        private val reprobing: MutableSet<String> = ConcurrentHashMap.newKeySet()

        // Commons posts held back because their author is not pinned yet, per scope: blob id hex → how many
        // rounds it has waited. Bounded like the other sets; a post whose profile never comes is quarantined
        // after MAX_PARK_ROUNDS rather than re-pulled forever.
        private val parked = ConcurrentHashMap<String, LinkedHashMap<String, Int>>()

        // Own-profile blobs a commons has tombstoned that we have already asked for a re-stamp over.
        private val reportedTombstones = ConcurrentHashMap<String, LinkedHashSet<String>>()

        // Ids a commons has tombstoned that we still hold — evicted by the room's own count rule while our
        // custody or outbox keeps the frame for its own TTL. Left in the local fold they would keep the
        // room unconverged (and every round listing) until we happened to drop them; a tombstone is final.
        private val tombstonesSeen = ConcurrentHashMap<String, LinkedHashSet<String>>()

        // scopeHex → when this scope's own peer last put something recent into it (see [notePeerPresence]).
        // The ONLY thing on this plane that says anything about the peer rather than about the spool, and the
        // reason it exists: a scope is derived from the pairwise ratchet root, so it is subscribed and
        // converged whether or not its peer has been online this month. Survives a reconnect — losing the
        // socket is our event, not theirs. Since ADR 2026-09.y5f3 it is also what [presentPeers] reads for the
        // LoRa plane's Internet cover and `AckSync`'s spool route — still never a gate on anything inbound.
        private val peerSeenAt = ConcurrentHashMap<String, Long>()

        // scopeHex → the routes' stamp ([ScopeStatus.peerLiveAt], ADR 2026-11.b9q8): what the LoRa cover, `AckSync` and
        // `ReadSync` read. Set only beside [peerSeenAt], on stricter evidence, so it never runs ahead of it.
        private val peerLiveAt = ConcurrentHashMap<String, Long>()

        // Serialises a heal round against a direct push (ADR 2026-09.y5f3): a push that lands between a
        // round's `accountedFor` read and its LIST would be pulled straight back into custody — the one
        // outcome the direct push exists to avoid. Never held across a call back into the mesh that could
        // push (nothing on the inbound path does; `AckSync` pushes from its own flush coroutine).
        private val round = Mutex()

        // What the next round must look at. A scope is dirty when its spool anchor moved ([handleDigest]),
        // it took a delivery ([handleEvent], a pull) or a direct push ([pushDirect]); every scope is dirty
        // when local custody changed ([markAllDirty]) and on the 60 s tick, which covers a change with no
        // event of its own — a swept frame, a lapsed attachment deferral, a stamp ageing out. A clean scope
        // costs a round nothing: no custody read, no fold, no `ahave`.
        private val dirty: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private val allDirty = AtomicBoolean(false)
        private val tickDue = AtomicBoolean(false)

        // Set from a round's start to its end ([healAll]), the marks drained at its start included; for [idle].
        private val healing = AtomicBoolean(false)

        /**
         * No round runs and none is marked: every mark this worker took has been looked at by a round that ran to its end.
         * For the lab scenarios ([ScopeSync.relaysIdle]).
         */
        @VisibleForTesting
        fun idle(): Boolean = !healing.get() && !allDirty.get() && !tickDue.get() && dirty.isEmpty()

        // The frames this round's scopes delivered with a final outcome, while a round runs ([healAll]); null between rounds.
        private val roundDelivered = AtomicReference<MutableList<CarriedFrame>?>(null)

        // The scope table as of the last reconcile: a change to it is what wakes this worker from there.
        @Volatile
        private var lastLive: Set<String> = emptySet()

        // scopeHex → what this worker pushes into it ([pushShape]) as of the last adopted table.
        private var lastShapes: Map<String, String> = emptyMap()

        // scopeHex → attachment hash → when a round last found nothing left to do for it: fetched, pushed
        // whole, dead, or past its frame's TTL. Skipped until a timed round finds the entry older than
        // ATTACHMENT_RECHECK_MS (the spool may have evicted it since), and dropped with the connection. A proved
        // photo is not here but in [provedUploads], which no recheck ages out.
        private val settledAttachments = ConcurrentHashMap<String, LinkedHashMap<String, Long>>()

        // scopeHex → the attachments of ours whose DM recipient provably holds the bytes ([LocalPass.PROVED], ADR
        // 2026-10.vy27). Never pushed, so the spool has nothing to evict and the proof never lapses: no timed recheck
        // asks again (#369). Guarded by [settledAttachments]' lock; kept until the frame naming one leaves the scope's
        // custody or the connection ends, so each is proved, counted and logged once per scope per connection.
        private val provedUploads = HashMap<String, MutableSet<String>>()

        // scopeHex → the attachments of ours a round settled without asking because this connection may not take
        // our uploads ([LocalPass.LOCKED]). Guarded by [settledAttachments]' lock; what [reopenUploads] un-settles
        // when a files ticket is accepted, so they go up without waiting for the hourly recheck.
        private val lockedUploads = HashMap<String, MutableSet<String>>()

        // scopeHex → the attachments of ours a round settled as larger than this connection's ticket admits
        // ([LocalPass.TOO_LARGE]), and the hashes the spool itself refused `size` for here, whatever we computed. Both
        // guarded by [settledAttachments]' lock, and both undone by [reopenUploads]: the next files ticket's `am` may
        // take them.
        private val tooLargeUploads = HashMap<String, MutableSet<String>>()
        private val sizeRefused = LinkedHashSet<String>()

        // The `err ticket` an `aput` drew here (`missing`, `expired`, `flags`, or `budget` without a pseudonym to mark), when, on
        // [pace], and the ticket accepted when it went: uploads stay locked at this relay for [UPLOAD_LOCK_MS], across
        // its connections, unless a files ticket of other bytes is accepted ([reopenUploads]).
        @Volatile
        private var uploadLock: UploadLock? = null

        // What this relay took, frames by blob id and attachments by id, kept across this worker's connections; and the
        // scopes a digest has answered on this connection, whose first one reads as a possible shed.
        private val sentFrames = UploadMemo(pace, uploadMemoCap)
        private val sentAttachments = UploadMemo(pace, uploadMemoCap)
        private val sentChunks = ChunkMemo(pace)
        private val digestSeen: MutableSet<String> = ConcurrentHashMap.newKeySet()

        // Each id's `rate` back-off here, frames and attachments, across connections; and the scopes re-subscribed after
        // a `not_subscribed` with no store since, whose repeat then parks.
        private val rateBackoff = RateBackoff(pace)

        // Kept across connections on purpose: a later `not_subscribed` from a relay with no store since then parks.
        private val resubbed: MutableSet<String> = ConcurrentHashMap.newKeySet()

        // Each scope's stamp demand at this relay, and the scopes it has digested, across connections.
        private val demands = StampDemands(pace)

        // What the last hello said about attachments ([SpoolStatus.seenAttachments]); kept across sessions.
        @Volatile
        private var seenAttachments: Boolean? = null

        @Volatile
        private var seenGates: Long? = null

        /** Keeps what [conn]'s hello said about attachments past this session, for a photo staged while it is down. */
        private fun rememberHello(conn: SpoolConnection) {
            seenAttachments = conn.limits?.attachments == true
            seenGates = conn.gates
            // Each stale commons gets one look per connection, in the SUB that follows: a slip its operator has fixed
            // unlocks the room.
            reprobing.clear()
            reprobing.addAll(staleCommons)
        }

        // scopeHex → the one pending re-look for an attachment a round could not finish (the spool has no
        // chunks yet, an upload half done, a deferral in force) — the old 15 s reconcile's cadence, paid
        // only by a scope that has such an attachment.
        private val attachmentRetries = ConcurrentHashMap<String, Job>()

        // Partially-received attachments, keyed "scopeHex|aHash". In memory by design (§9.5): the
        // plane persists nothing, and the spool's bitmap makes a restarted download cheap to resume.
        private val assemblies = ConcurrentHashMap<String, ScopeAttachments.Assembly>()
        private val wakeup = Channel<Unit>(Channel.CONFLATED)

        // A route change asking for the next dial now rather than at the end of the backoff (see
        // [onRouteChanged]). Conflated: two changes during one wait are one reason to dial.
        private val redial = Channel<Unit>(Channel.CONFLATED)

        @Volatile
        private var job: Job? = null

        @Volatile
        private var connection: SpoolConnection? = null

        // The ticket presented on the current connection, so a store change that is not a new import (an answer's
        // verdict, a clear) never sends the same bytes twice on one connection. Reset with every session.
        @Volatile
        private var presented: HeldTicket? = null

        // The files ticket the spool accepted on the current connection: the one an `aput` goes under ([uploadRefused]). Reset
        // with every session.
        @Volatile
        private var acceptedTicket: HeldTicket? = null
        private val presentLock = Mutex()

        // The most recent `err` code this spool answered with, for diagnostics. Cleared on a clean
        // connect so a stale refusal doesn't outlive the condition that caused it — and only then, so a
        // dial verdict (`unreachable`, `no_hello`) holds through the next attempt rather than flickering
        // back to "connecting" for the seconds the socket is being tried again.
        @Volatile
        private var lastError: String? = null

        // Sessions in a row that ended without a completed hello (see [SpoolStatus.dialFailures]).
        @Volatile
        private var dialFailures = 0

        // The last `err` this session's field log line named, so a refusal repeated every round is one line (an edge).
        @Volatile
        private var errLogged: String? = null

        // When the last dial began (see [SpoolStatus.lastDialAt]).
        @Volatile
        private var lastDialAt: Long? = null

        // What this spool answered at `/source` during the current session (§13 offer, [SpoolSoftware]).
        // Fetched once per handshake rather than remembered across them, because a redeploy is exactly what
        // drops the connection — so a build shown beside "connected" is the build that is connected.
        @Volatile
        private var software: SpoolSoftware? = null

        // A `Retry-After` the last dial came back with, in ms, consumed by the next backoff. Written and
        // read only by session()/runLoop(), which are the same coroutine.
        private var retryFloorMs = 0L

        // The fault *we* ended the last session on (see [SpoolConnection.fault]), carried through the next
        // one so [lastError] keeps saying it: a spool that answers the hello and nothing else would
        // otherwise read as connected for the minutes it takes to strike out again, and unresponsive for
        // the two seconds in between. Cleared once a session ends on the spool's terms instead.
        private var carriedFault: String? = null

        fun ensureRunning(host: CoroutineScope) {
            if (job?.isActive == true) return
            job = host.launch { runLoop() }
        }

        fun stop() {
            job?.cancel()
            job = null
            cancelAttachmentRetries()
            connection?.close(SpoolCloseCode.NORMAL, "stopping")
            connection = null
        }

        private fun cancelAttachmentRetries() {
            attachmentRetries.values.forEach { it.cancel() }
            attachmentRetries.clear()
        }

        fun wake() {
            wakeup.trySend(Unit)
        }

        /** [scopeHex] has something to look at: run a round for it now. */
        fun markDirty(scopeHex: String) {
            dirty += scopeHex
            wake()
        }

        /** Every scope has something to look at — local custody moved. */
        fun markAllDirty() {
            allDirty.set(true)
            wake()
        }

        /**
         * Takes the reconciled scope table: [forgetScopesNotIn] for what left this relay, and whether the scopes that
         * belong here differ from the ones this worker last adopted — the only reason a reconcile wakes the heal loop.
         * A scope whose relays moved onto this one (ADR 2026-10.8kfx) is a change here as much as a new one.
         */
        fun adoptScopes(
            all: List<Scope>,
            forgetOnDisk: Boolean = true,
        ): Boolean {
            val table = all.filter { it.belongsAt(url) }
            val live = table.mapTo(HashSet()) { it.idHex }
            forgetScopesNotIn(live)
            adoptAccounted(table, live, forgetOnDisk)
            dirty.retainAll(live)
            synchronized(settledAttachments) {
                settledAttachments.keys.retainAll(live)
                provedUploads.keys.retainAll(live)
                lockedUploads.keys.retainAll(live)
                tooLargeUploads.keys.retainAll(live)
            }
            // A scope that stayed but now takes a different push set — a live DM scope that became the retiring
            // one our reset rides, or the reset's ephemeral cleared on the answer (ADR 2026-10.j67x) — is healed
            // now: the round that ran on the custody change may have judged the reset against the old table, and
            // nothing else marks the scope before the 60 s tick.
            val shapes = table.associate { it.idHex to pushShape(it) }
            val reshaped = shapes.filter { (id, shape) -> lastShapes[id]?.let { it != shape } == true }.keys
            dirty += reshaped
            val changed = live != lastLive || reshaped.isNotEmpty()
            lastLive = live
            lastShapes = shapes
            return changed
        }

        /**
         * [accountedLedger]'s half of [adoptScopes]: a DM or pair scope new to this worker takes its stored ids, before
         * any round can list it; a scope that left a table this worker had adopted it in takes its rows. Only a scope
         * seen here and then seen gone is forgotten, never one a table simply lacks: one derived before the ratchet
         * roots load has no DM scope, and an empty one ([forgetOnDisk] false) is as likely that as the last contact
         * gone. Their rows go by expiry.
         */
        private fun adoptAccounted(
            table: List<Scope>,
            live: Set<String>,
            forgetOnDisk: Boolean,
        ) {
            val entered = table.filter { it.idHex !in lastLive && it.commonsId == null }
            val left = lastLive - live
            synchronized(accounted) {
                for (scope in entered) {
                    val ids = takeStoredAccounted(spoolKey, scope.idHex)
                    if (ids.isEmpty()) continue
                    val fold = accounted.getOrPut(scope.idHex) { LinkedHashMap() }
                    val disk = onDisk.getOrPut(scope.idHex) { HashSet() }
                    for (idHex in ids) {
                        val id = unhexOrNull(idHex) ?: continue
                        fold.putIfAbsent(idHex, ScopeCrypto.fnv64(id))
                        disk += idHex
                    }
                }
                val gone = left.filterTo(HashSet()) { it in onDisk }
                onDisk.keys.retainAll(live)
                if (forgetOnDisk && gone.isNotEmpty()) diskOps += SpoolAccountedLedger.Op.ForgetScopes(gone)
            }
        }

        /** Writes the ledger changes queued since the last call, in order, in one transaction. A store that fails is logged. */
        private suspend fun flushAccounted() {
            diskWrite.withLock {
                val ops = synchronized(accounted) { diskOps.toList().also { diskOps.clear() } }
                if (ops.isEmpty()) return
                runCatching { accountedLedger.apply(spoolKey, ops) }
                    .onFailure { log("${SpoolUrl.host(url)}: accounted ledger write failed: ${it.javaClass.simpleName}") }
            }
        }

        /**
         * Until when a blob newly accounted in [scope] may be written to disk, or null when it must stay in memory. Asked
         * only for a copy the router admitted: one it dropped as a duplicate stays in memory whatever its frame did, since
         * the copy that won the dedup may have been another sender's junk under the same cleartext id, or may be decrypting
         * still (security- and crypto-reviewer, ADR 2026-11.p76f). Such a frame costs the next restart one re-pull, which
         * the router admits, and its open then decides.
         */
        private fun persistUntil(
            scope: Scope,
            env: RelayEnvelope,
        ): Long? = if (scope.commonsId != null || openLater(env.id)) null else clock() + boundsFor(scope).ttlMs

        /** What decides a scope's push set beyond its id: retiring, and the pending reset it takes. */
        private fun pushShape(scope: Scope): String = "${scope.retiring}:${scope.resetInit?.let { hex(it) }.orEmpty()}"

        /** Asks for the next dial now, unless this worker already has a spool talking to it. */
        fun redialNow() {
            if (connection?.isReady != true) redial.trySend(Unit)
        }

        /**
         * Drops every per-scope set for a scope that left the table — a commons left, a retiring DM scope
         * past its drain window. The sets are keyed by scope and otherwise never pruned, and for a commons
         * the accounted set is load-bearing the other way: a room left and rejoined on the same connection
         * would otherwise never re-pull what it had already accounted, and its history would stay gone. The
         * spool's own subscription outlives this (there is no `unsub` record); [mine] keeps its events out.
         */
        fun forgetScopesNotIn(live: Set<String>) {
            // A pending leave push's scope keeps what that push needs: its subscription, a demanded stamp and the stamp itself.
            val kept = live + leavePinned.keys
            sentFrames.markScopesLeft(kept)
            sentAttachments.markScopesLeft(kept)
            stamps.keys.retainAll(kept)
            stampDemanded.retainAll(kept)
            demands.retain(kept)
            heldUntil.keys.retainAll(kept)
            shedHere.retainAll(kept)
            for (map in listOf(
                spoolDigests,
                spoolCounts,
                localDigests,
                localCounts,
                peerSeenAt,
                peerLiveAt,
                pinnedBounds,
                refusedUntil,
                rateHeldUntil,
            )) {
                map.keys.retainAll(live)
            }
            for (sets in listOf(invalid, accepted, reportedTombstones, tombstonesSeen)) {
                synchronized(sets) { sets.keys.retainAll(live) }
            }
            synchronized(accounted) { accounted.keys.retainAll(live) }
            synchronized(custodied) { custodied.keys.retainAll(live) }
            synchronized(heldBack) {
                heldBack.keys.retainAll(live)
                untestedHeld.keys.retainAll(live)
            }
            synchronized(waitingOpen) {
                waitingOpen.keys.retainAll(live)
                rePulled.keys.retainAll(live)
            }
            stampedSubs.retainAll(live)
            subSentUnderDemand.retainAll(live)
            synchronized(invalidAttachments) { invalidAttachments.keys.retainAll(live) }
            synchronized(parked) { parked.keys.retainAll(live) }
            // And the connection's own record, or a scope that comes back is never SUBbed again and its heal
            // round waits forever for a digest that was already answered before it left.
            connection?.retainSubscriptions(kept)
        }

        // Scope hex → leave pushes still to run here ([leavePush]): their subscriptions outlive the table, so a derivation that
        // drops the group's scope before the push gets the round leaves the push its gate.
        private val leavePinned = ConcurrentHashMap<String, Int>()

        /**
         * The places at this relay a held re-seal to [peerId] is owed at (the session-set contract §11, revision 137 item 1):
         * each of the peer's live DM scopes here the plan admits and that isn't parked (subscribed, in flight or rate-held).
         */
        fun markPlaces(peerId: String): List<ResealHold.MarkPlace> {
            val now = clock()
            return scopes
                .filter { liveDmScopeOf(it, peerId) && it.belongsAt(url) && it.idHex in admitted && (refusedUntil[it.idHex] ?: 0L) <= now }
                .map { ResealHold.MarkPlace(url, it.idHex, it.set) }
        }

        /** [pushDirect] of a group leave into [targets], to run detached ([ScopeSync.pushGroupLeave], [LeavePush]). */
        fun leavePush(
            targets: List<Scope>,
            env: RelayEnvelope,
            wire: WireEnvelope,
        ): LeavePush = LeavePush(targets.map { it.idHex }, leavePinned) { pushLeave(targets, env, wire) }

        // Whether [scope] is in the table now: a round or a push that suspended since it was handed the scope asks again.
        private fun inTable(scope: Scope): Boolean = scopes.any { it.idHex == scope.idHex }

        /**
         * A push's guard ([SpoolConnection.push]): [scope] in the table, then [upload] written before the wire (ADR
         * 2026-11.b9q8), then the table read again after that write, so a scope dropped meanwhile takes nothing and the
         * record is undone exactly.
         */
        private suspend fun tableGuard(
            scope: Scope,
            upload: OwnUploads.Pending,
        ): Boolean {
            if (!inTable(scope)) return false
            upload.take()
            if (inTable(scope)) return true
            upload.undo()
            return false
        }

        /**
         * [leavePush]'s push: the group's scope is gone from the table once it runs, so no round carries the leave here. One
         * that a parked scope here kept out goes again when the park ends, while its pin keeps the subscription, at most
         * [LEAVE_TRIES] times in all.
         */
        private suspend fun pushLeave(
            targets: List<Scope>,
            env: RelayEnvelope,
            wire: WireEnvelope,
        ): Boolean {
            val parkEnd = { targets.mapNotNull { scope -> pushesHeldUntil(scope.idHex).takeIf { at -> at > clock() } }.minOrNull() }
            // The group's scope has left the table by design: the leave goes there regardless.
            return pushPastParks(LEAVE_TRIES, MAX_REFUSAL_PARK_MS, clock, parkEnd) { pushDirect(targets, env, wire, tableOnly = false) }
        }

        /**
         * Whether, and how, this worker's live connection may be asked for a TURN credential, or null when it is no
         * candidate at all: no completed hello that carried `turn`, or (without a ticket) no answered SUB for one of
         * [hexes] — a digest arrived, so the spool counts the subscription. A ticket that grants TURN, accepted or
         * on its way, qualifies on its own (C-7.6-21). A spool that gates TURN (bit 0 of `entGates`) without one is a
         * [TurnAsk] with no connection: a skip worth saying, since S-7.6-16 would only refuse it. One that gates only
         * other verbs is asked like an unticketed spool (C-7.6-30). Lock-free like [status]; the connection is
         * concurrency-safe for requests.
         */
        fun turnAsk(hexes: Collection<String>): TurnAsk? {
            val conn = connection?.takeIf { it.isReady && it.turn } ?: return null
            val host = SpoolUrl.host(url)
            return when {
                conn.ticketedTurn -> TurnAsk(host, conn, ticketed = true)
                conn.gated(SpoolTicket.FL_TURN) -> TurnAsk(host, connection = null, ticketed = false)
                hexes.any(spoolDigests::containsKey) -> TurnAsk(host, conn, ticketed = false)
                else -> null
            }
        }

        /** The STUN URIs this worker's live connection advertised; none while it has no completed hello. */
        fun stunUrls(): List<String> = connection?.takeIf { it.isReady }?.stun.orEmpty()

        /** The live connection's `turnHosts` where it would issue this phone TURN ([turnForUs]); else none. */
        fun measuredTurnHosts(): List<String> = connection?.takeIf { turnForUs() }?.turnHosts.orEmpty()

        /** [SpoolStatus.turnForUs] for this worker's live connection. */
        fun turnForUs(): Boolean =
            connection?.takeIf { it.isReady && it.turn }?.let { it.ticketedTurn || !it.gated(SpoolTicket.FL_TURN) } == true

        /**
         * Whether this worker's live connection would take a cast for [scope]: the scope belongs here and its SUB was
         * answered (a digest arrived, so the spool counts the subscription), and the connection's own rule holds —
         * casts advertised, and where its HELLO gates casts a cast ticket here, or [peerTicketed]: the gate passed on
         * another's word (a peer's or a call member's flag) or for a group beacon ([canCastGroup]). Lock-free like [turnAsk].
         */
        fun canCast(
            scope: Scope,
            peerTicketed: Boolean,
        ): Boolean {
            val conn = connection ?: return false
            return scope.belongsAt(url) && spoolDigests.containsKey(scope.idHex) && conn.canCast(scope.idHex, peerTicketed)
        }

        /**
         * What this worker's live connection says of a group call's chunk for [scope] ([groupCastReach]): nothing unless
         * it is ready and [carries] the scope; no casts where its hello advertised none; carried where [canCast] holds
         * with [unlocked]; else locked where its hello gates casts by ticket.
         */
        fun castReach(
            scope: Scope,
            unlocked: Boolean,
        ): GroupCastReach {
            val conn = connection?.takeIf { it.isReady } ?: return GroupCastReach.NONE
            return when {
                !carries(scope) -> GroupCastReach.NONE
                conn.cast == null -> GroupCastReach.NO_CASTS
                canCast(scope, unlocked) -> GroupCastReach.CARRIED
                conn.gated(SpoolTicket.FL_CAST) -> GroupCastReach.LOCKED
                else -> GroupCastReach.NONE
            }
        }

        /** Whether this worker's live connection carries [scope]: it lives here and its SUB was answered. */
        fun carries(scope: Scope): Boolean = connection != null && scope.belongsAt(url) && spoolDigests.containsKey(scope.idHex)

        /**
         * Whether this worker's live connection would take our upload of an attachment of [size] bytes into [scope] it
         * [carries]: the spool takes attachments and one this large, our uploads are open here, and the ticket's chunk
         * limit holds it — the gates [passLocally] and [pushAttachment] meet, asked ahead.
         */
        fun takesUpload(
            scope: Scope,
            size: Int,
        ): Boolean {
            val conn = connection ?: return false
            val limits = conn.limits?.takeIf { it.attachments } ?: return false
            return carries(scope) &&
                size <= ScopeAttachments.MAX_ATTACHMENT_BYTES &&
                limits.maxAttachBytes.let { it == null || size <= it } &&
                uploadsOn(conn) == SpoolUploads.Open &&
                conn.uploadLimitChunks().let { it == null || ScopeAttachments.chunkCount(size) <= it }
        }

        /** Whether [scope]'s own peer put something recent into it on this spool within [lingerMs] of [now]. */
        fun peerSeenWithin(
            scope: Scope,
            now: Long,
            lingerMs: Long,
        ): Boolean = peerSeenAt[scope.idHex]?.let { now - it <= lingerMs } == true

        /** Whether this phone's own ticket unlocks casts on this worker's live connection. */
        fun castTicketed(): Boolean = connection?.takeIf { it.isReady && it.cast != null }?.ticketedCast == true

        /**
         * Whether this worker's live connection would take a sig for [scope]: the scope belongs here, its SUB was answered,
         * and the hello advertised sigs ([SpoolConnection.canSig]). Lock-free like [canCast].
         */
        fun canSig(scope: Scope): Boolean {
            val conn = connection ?: return false
            return scope.belongsAt(url) && spoolDigests.containsKey(scope.idHex) && conn.canSig(scope.idHex)
        }

        /** The bytes queued on the live connection's socket now (0 with none). */
        fun queuedBytes(): Long = connection?.queuedBytes() ?: 0L

        /** Sends one sealed sig for [scope] on the live connection; false when it would not leave here. */
        fun sigOut(
            scope: Scope,
            data: ByteArray,
        ): Boolean {
            val conn = connection ?: return false
            return canSig(scope) && conn.sigOut(scope.id, data)
        }

        /** Sends one sealed cast for [scope] on the live connection; false when it would not leave here. */
        fun castOut(
            scope: Scope,
            data: ByteArray,
            peerTicketed: Boolean,
        ): Boolean {
            val conn = connection ?: return false
            return canCast(scope, peerTicketed) && conn.castOut(scope.id, data, peerTicketed)
        }

        /**
         * Presents this host's ticket on [conn] if one is held and presentable and it is not the ticket already
         * presented on this connection — so an import shows up at once (and replaces the accepted one), while a
         * refusal or an answer's own verdict write never re-sends the same bytes on the same connection (C-7.6-19).
         * The connection itself refuses a spool that never advertised `ent` and a ticket for another host.
         */
        private suspend fun presentTicket(conn: SpoolConnection) {
            val store = tickets ?: return
            if (!conn.ent || !conn.isReady) return
            // The session and the store watch both call this; one at a time, or both could send the same bytes.
            presentLock.withLock {
                val ticket = store.presentable(url) ?: return
                if (presented?.sameAs(ticket) == true) return
                presented = ticket
                if (conn.present(ticket)) log("${SpoolUrl.host(url)}: ticket presented (exp ${ticket.claims.exp})")
            }
        }

        /** The spool answered a ticket this worker presented: apply the refusal policy and say what came back. */
        private suspend fun ticketAnswered(
            ticket: HeldTicket,
            reply: SpoolReply,
        ) {
            val host = SpoolUrl.host(url)
            val failed = reply as? SpoolReply.Failed
            when {
                failed == null -> {
                    log("$host: ticket accepted (exp ${ticket.claims.exp}, fl ${ticket.claims.fl})")
                    tickets?.answered(url, ticket, refusal = null)
                    if (ticket.grantsFiles) {
                        acceptedTicket = ticket
                        reopenUploads(ticket)
                    }
                }

                failed.code == SpoolErrCode.TICKET -> {
                    val word = failed.msg ?: failed.code
                    log("$host: ticket refused: $word")
                    tickets?.answered(url, ticket, refusal = word)
                }

                // `rate`, `internal`: no verdict on the ticket. The next connection presents it again.
                else -> {
                    log("$host: ticket not answered: ${failed.code}")
                }
            }
        }

        /**
         * Whether [conn] may take this phone's uploads (C-7.6-24): the connection's own answer ([SpoolConnection.uploads])
         * narrowed by what this plane learned from the spool — an `aput` it refused here, and a pseudonym whose day is
         * spent at this relay ([spentUploads]). Lock-free; read before every push and by [status].
         */
        fun uploadsOn(conn: SpoolConnection): SpoolUploads {
            val own = conn.uploads()
            val refusal = uploadLock?.takeIf { pace() - it.at < UPLOAD_LOCK_MS }?.word
            return when {
                !conn.gated(SpoolTicket.FL_FILES) -> own
                refusal == SpoolUploads.BUDGET -> SpoolUploads.Spent
                refusal != null -> SpoolUploads.Locked(refusal)
                own == SpoolUploads.Open && spentUploads[spentKey()]?.let { it == conn.uploadPseudonym() } == true -> SpoolUploads.Spent
                else -> own
            }
        }

        // The spent mark's key: the host name a ticket's `aud` names, so it is the relay the ticket was issued for.
        private fun spentKey(): String = SpoolUrl.hostname(url) ?: url

        /**
         * An `aput` here drew `err ticket` [word] (C-7.6-24): `budget` spends the connection's ticket pseudonym at this
         * relay for its day, anything else locks this relay's uploads for an hour, across its connections, unless a files
         * ticket of other bytes is accepted. Nothing is retried: the attachment is settled by the caller, and the next
         * ones are settled without asking.
         */
        private fun uploadRefused(
            conn: SpoolConnection,
            word: String?,
            under: HeldTicket?,
        ) {
            val reason = word ?: SpoolUploads.MISSING
            val pseudonym = conn.uploadPseudonym()
            if (reason == SpoolUploads.BUDGET && pseudonym != null) {
                spentUploads[spentKey()] = pseudonym
            } else {
                uploadLock = UploadLock(reason, pace(), under)
            }
            log("${SpoolUrl.host(url)}: uploads refused: $reason")
        }

        /**
         * The spool accepted [ticket], which grants files: the refusal lock lifts, and unless its pseudonym is the one
         * spent here today, uploads open again on this connection — a spent mark for another pseudonym goes, and every
         * attachment a round settled as [LocalPass.LOCKED] is looked at on the next round rather than an hour later.
         */
        private fun reopenUploads(ticket: HeldTicket) {
            // The same bytes the lock was drawn under keep it: only a different ticket earns another try.
            val lock = uploadLock
            if (lock != null && pace() - lock.at < UPLOAD_LOCK_MS && lock.ticket?.sameAs(ticket) == true) return
            uploadLock = null
            val pseudonym = ticket.pseudonym
            val key = spentKey()
            if (pseudonym != null && spentUploads[key] == pseudonym) return
            if (pseudonym != null) spentUploads.remove(key)
            synchronized(settledAttachments) {
                for ((scopeHex, hashes) in lockedUploads) settledAttachments[scopeHex]?.keys?.removeAll(hashes)
                lockedUploads.clear()
                // A new ticket's `am` may take what the last one did not (C-7.6-32).
                for ((scopeHex, hashes) in tooLargeUploads) settledAttachments[scopeHex]?.keys?.removeAll(hashes)
                tooLargeUploads.clear()
                sizeRefused.clear()
            }
            markAllDirty()
        }

        fun status(all: List<Scope>): SpoolStatus =
            SpoolStatus(
                url = url,
                // The hello, not the socket: see [SpoolStatus.connected].
                connected = connection?.isReady == true,
                powBits = connection?.powBits ?: 0,
                lastError = lastError,
                dialFailures = dialFailures,
                lastDialAt = lastDialAt,
                // Gated on the whole capability, not the single field: §7.3's three limits arrive
                // together or not at all, and a partial set means we must send no attachment record.
                maxAttachBytes = connection?.limits?.takeIf { it.attachments }?.maxAttachBytes,
                adverts = connection?.takeIf { it.isReady }?.adverts,
                rooms = advertisedRooms(all),
                software = connection?.let { software },
                ent = connection?.takeIf { it.isReady }?.ent == true,
                stun = stunUrls(),
                ticket = connection?.takeIf { it.isReady }?.ticketState() ?: SpoolTicketState.None,
                turn = connection?.takeIf { it.isReady }?.turn == true,
                turnHosts = connection?.takeIf { it.isReady }?.turnHosts.orEmpty(),
                turnForUs = turnForUs(),
                cast = connection?.takeIf { it.isReady }?.cast,
                sig = connection?.takeIf { it.isReady }?.sig,
                entGates = connection?.takeIf { it.isReady }?.gates ?: 0L,
                uploads = connection?.takeIf { it.isReady }?.let(::uploadsOn) ?: SpoolUploads.Open,
                uploadLimitChunks = connection?.takeIf { it.isReady }?.uploadLimitChunks(),
                seenAttachments = seenAttachments,
                seenGates = seenGates,
                staleCommons = staleRooms(all),
                scopes =
                    mine(all, connection).map { scope ->
                        ScopeStatus(
                            scopeHex = scope.idHex,
                            label = scope.label,
                            localCount = localCounts[scope.idHex] ?: 0,
                            spoolCount = spoolCounts[scope.idHex] ?: 0,
                            // An anchor we hold from the spool that matches ours. Unknown on both sides — a
                            // scope derived before its SUB is answered, or between sessions (the anchors go
                            // with the connection) — is not agreement: the lab's `awaitScope` and the row read
                            // "converged" for a scope no relay had ever heard of once the table started
                            // deriving on events (ADR 2026-09.dcah) rather than after a poll the dial beat.
                            converged = spoolDigests[scope.idHex]?.let { it == localDigests[scope.idHex] } == true,
                            invalidCount = invalid[scope.idHex]?.size ?: 0,
                            retiring = scope.retiring,
                            accountedCount = accountedFor(scope.idHex).size,
                            peerSeenAt = peerSeenAt[scope.idHex],
                            peerLiveAt = peerLiveAt[scope.idHex],
                            ownUploads = ownUploads.count(scope.idHex),
                            pair = scope.pair,
                            pendingReset = scope.resetInit != null,
                        )
                    },
            )

        /**
         * Asks this spool what it is running (spec-external, [SpoolSoftware]) and files the answer against
         * the session that asked. The identity check is what keeps a straggling answer — a slow route, a
         * session that ended while the GET was in flight — off the *next* connection's row.
         */
        private suspend fun readSoftware(conn: SpoolConnection) {
            val answer = dialer.fetchSoftware(url)
            if (connection === conn) software = answer
        }

        private suspend fun runLoop() {
            var failures = 0
            while (currentCoroutineContext().isActive) {
                if (!online()) {
                    // No validated route: a dial can only fail, and would be counted against a relay that
                    // did nothing — the relay row already says the phone is offline. Wait for a new network
                    // (`onRouteChanged` → [redialNow]) or look again on a slow cadence: the same network
                    // re-validating (a captive login) fires no route change.
                    withTimeoutOrNull(OFFLINE_RECHECK_MS) { redial.receive() }
                    continue
                }
                val reached = session()
                failures = if (reached) 0 else failures + 1
                // Doubling to a minute for the first ten failures, then on to fifteen: a relay that is simply
                // gone used to be dialled ~1,440 times a day at the 60 s ceiling, each one a DNS lookup, a
                // TCP connect and a TLS handshake on a radio that could otherwise sleep.
                val wait = SpoolBackoffPolicy.waitMs(failures)
                // A spool refusing us at the transport layer (it is at its connection cap) says how long
                // to stay away. Honour it as a floor only: replacing the backoff would forget how long we
                // have already been failing, and dropping the jitter would re-synchronise every client one
                // full spool turned away in the same instant — the exact population it was trying to shed.
                val floor = retryFloorMs
                retryFloorMs = 0L
                if (floor > 0) {
                    // The spool's own ask is never shortened: a new network changes nothing about its load.
                    delay(maxOf(wait, floor) + jitter())
                } else if (withTimeoutOrNull(wait + jitter()) { redial.receive() } != null) {
                    // A new default network is a new situation: the failures counted against the old route
                    // say nothing about this one, so the backoff starts over as well.
                    failures = 0
                }
            }
        }

        /** One connection lifetime. Returns whether the handshake completed — that drives the backoff. */
        private suspend fun session(): Boolean {
            val host = this@ScopeSync.session ?: return false
            val dialedAt = clock()
            lastDialAt = dialedAt
            val socket = dialer.dial(url) ?: return unreached(dialedAt)
            errLogged = null
            val conn = connect(socket)
            software = null
            presented = null
            acceptedTicket = null
            connection = conn
            digestSeen.clear()
            val pump = host.launch { for (bytes in socket.incoming) conn.onMessage(bytes) }
            // The socket dying before (or instead of) the spool's hello must resolve the handshake rather
            // than park this worker forever; so must a spool that opens the socket and then says nothing.
            // The wake is what ends the session *now* rather than at the next tick: the loop below is
            // otherwise asleep in `wakeup.receive()` for up to a minute after the socket is already gone.
            pump.invokeOnCompletion {
                conn.onClosed()
                wake()
            }
            val ready = withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) { conn.awaitReady() } == true
            val readyAt = clock()
            // A socket that opened and never carried a hello is dropped as our own verdict, through
            // `abort` like every client-side close (ADR 2026-09.amzn), so the backoff grows and the status
            // says so instead of reading "connecting" forever. Both guards matter: the dialer writes
            // `closeReason` before the pump's completion closes the connection, so `isOpen` alone would
            // relabel a transport death as this fault.
            if (!ready && conn.isOpen && socket.closeReason == null) conn.abort(NO_HELLO)
            if (ready) {
                rememberHello(conn)
                subPacer.onConnected()
                // Paired with the dialer's "spool socket failed" line: together they bound when a frame could reach
                // the spool (a call offer queued in between went out on the next hello, possibly after its end).
                log("${SpoolUrl.host(url)}: connected (hello ${readyAt - dialedAt} ms after the dial)")
                fieldUp(conn, readyAt - dialedAt)
                dialFailures = 0
                // A route change that landed during this handshake asked for a dial that this hello has
                // now answered; left in the channel it would fire an immediate re-dial, with the backoff
                // reset, whenever this session ends — hours from now, against a route that may be fine.
                redial.tryReceive()
                // A completed hello is the whole condition behind a dial verdict, so it retires here — not
                // on an answered request like `unresponsive`, which an idle converged session never makes.
                retireFault(NO_HELLO)
                // A fresh handshake clears a stale refusal — unless the refusal is still in force: a fault
                // of our own carried from the last session, or a scope the spool refused and we parked.
                if (carriedFault == null && refusedUntil.values.none { it > clock() }) lastError = null
                // Off the session's own path: this is one diagnostics row, and a spool that is slow to serve
                // an HTTP route must not hold up the heal loop it answers records on.
                host.launch { readSoftware(conn) }
                val ticketWatch = presentAndWatchTickets(conn, host)
                subscribe(conn, mine(scopes, conn))
                republishPresence() // a connected spool is what makes a stamped peer count
                // The tick is a mark like any other, so a scope busy with events still gets its full pass and
                // a woken round can tell it was not the tick (the rig's clock is frozen, so a deadline could
                // not be computed from it). The anchors were cleared with the last session, so the SUB answers
                // mark every scope dirty and the first round follows them.
                val ticker =
                    host.launch {
                        while (isActive) {
                            delay(tickIntervalMs)
                            tickDue.set(true)
                            wake()
                        }
                    }
                try {
                    while (pump.isActive && currentCoroutineContext().isActive) {
                        wakeup.receive()
                        // A conflated token is handed over without suspending; a round that marks its own
                        // scope again would otherwise run back to back and starve the pump and the ticker.
                        yield()
                        healRound(conn)
                    }
                } finally {
                    ticker.cancel()
                    ticketWatch?.cancel()
                    log("${SpoolUrl.host(url)}: disconnected after ${(clock() - dialedAt) / MS_PER_S} s")
                }
            }
            pump.cancel()
            val reached = endSession(socket, conn, ready)
            fieldEnd(socket, conn, ready, dialedAt, readyAt)
            return reached
        }

        /**
         * C-7.6-19: the ticket goes right after the hello, ahead of the first SUB, and again whenever a different one
         * is imported while this connection lives; only an `ent` spool is watched for one. Each time, the TURN servers
         * this hello names become measurable once its ticket is on its way (C-7.6-52). The watch, on [host], or null.
         */
        private suspend fun presentAndWatchTickets(
            conn: SpoolConnection,
            host: CoroutineScope,
        ): Job? {
            presentTicket(conn)
            publishTurnHosts()
            val store = tickets?.takeIf { conn.ent } ?: return null
            return host.launch {
                store.changes.collect {
                    presentTicket(conn)
                    publishTurnHosts()
                }
            }
        }

        /** The dial [session] began at [dialedAt] got no socket at all: the URL could not be dialled. Never reached. */
        private fun unreached(dialedAt: Long): Boolean {
            lastError = UNREACHABLE
            dialFailures++
            field.record(FieldEvent.SpoolFail(relayKey, SpoolVerdict.UNREACHABLE, clock() - dialedAt, dialFailures))
            return false
        }

        /** The field log's line for a completed hello, [helloMs] after its dial: what the hello offered. */
        private fun fieldUp(
            conn: SpoolConnection,
            helloMs: Long,
        ) = field.record(
            FieldEvent.SpoolUp(
                relay = relayKey,
                helloMs = helloMs,
                fails = dialFailures,
                powBits = conn.powBits,
                attachments = conn.limits?.attachments == true,
                ent = conn.ent,
                turn = conn.turn,
                cast = conn.cast != null,
            ),
        )

        /**
         * The field log's line for a session [endSession] just filed: a dial that never reached a hello, or a session
         * that did. Its reason is how this connection ended — our fault, else the spool's close, else nothing said —
         * never [lastError], which can be an older refusal still standing.
         */
        private fun fieldEnd(
            socket: SpoolSocket,
            conn: SpoolConnection,
            ready: Boolean,
            dialedAt: Long,
            readyAt: Long,
        ) {
            val (reason, code) = SpoolVerdict.of(conn.fault ?: socket.closeReason)
            field.record(
                if (ready) {
                    FieldEvent.SpoolDown(relayKey, reason, clock() - readyAt, ours = conn.fault != null, code = code)
                } else {
                    FieldEvent.SpoolFail(relayKey, reason, clock() - dialedAt, dialFailures, code, socket.retryAfterMs)
                },
            )
        }

        /** The relay as the field log keys it: its URL without the `?k=` token (a pseudonym is made of it). */
        private val relayKey get() = SpoolUrl.redact(url)

        /**
         * Files an `err` [code] the spool answered (or one of our own verdicts on what it sent): the counter, the status
         * row's [lastError], and a field log line when it differs from the last one this session logged.
         */
        private fun refused(code: String) {
            metrics.onSpoolError()
            lastError = code
            if (code == errLogged) return
            errLogged = code
            field.record(FieldEvent.SpoolErr(relayKey, SpoolVerdict.of(code).first))
        }

        /**
         * The teardown half of [session]: files the diagnosis this connection produced, then drops every
         * per-connection set. Returns whether the session counted as reached — that drives the backoff.
         */
        private fun endSession(
            socket: SpoolSocket,
            conn: SpoolConnection,
            ready: Boolean,
        ): Boolean {
            conn.onClosed()
            // A close code is the only explanation we get for auth/version/abuse rejections, and the
            // handshake itself never fails "loudly" — record it before the socket is discarded.
            socket.closeReason?.let { lastError = it }
            // Unless we ended it ourselves: the spool echoes our close back as a bare `close 1000`, which
            // would bury the one diagnosis this connection produced. Read after the close reason on purpose.
            val fault = conn.fault
            if (fault != null) {
                lastError = fault
            } else if (lastError == carriedFault) {
                lastError = socket.closeReason // the carried fault is over: this session ended on the spool's terms
            }
            carriedFault = fault
            retryFloorMs = socket.retryAfterMs ?: 0L
            socket.close(SpoolCloseCode.NORMAL, "done")
            if (!ready) dialFailures++
            connection = null
            republishPresence() // and a disconnected one covers nobody
            if (ready) publishTurnHosts() // nor names a TURN server to measure (C-7.6-52)
            spoolDigests.clear()
            pinnedBounds.clear()
            // The per-connection race guard goes; the §9.6 accounted set deliberately does NOT. Dropping
            // `accepted` is what lets a custody wipe re-converge by the ordinary route (everything still
            // live is simply re-pulled); dropping `accounted` only re-pulls what can never be held, which
            // is the reconnect storm ADR 062 is about.
            accepted.clear()
            synchronized(custodied) { custodied.clear() }
            // What a round settled was settled against THIS spool's chunk store; the next session asks again.
            synchronized(settledAttachments) {
                settledAttachments.clear()
                provedUploads.clear()
                lockedUploads.clear()
                tooLargeUploads.clear()
                sizeRefused.clear()
            }
            cancelAttachmentRetries()
            // A session we had to abort is not "reached": the backoff must grow, or an unresponsive spool
            // is dialled again a second later and the whole strike budget spent on it once a minute.
            return ready && fault == null
        }

        private fun connect(socket: SpoolSocket) =
            SpoolConnection(
                url = url,
                link = socket,
                onDigest = { handleDigest(it) },
                onEvent = { handleEvent(it) },
                onScopeError = { scopeHex, code, retryMs -> handleScopeError(scopeHex, code, retryMs) },
                onTicketAnswer = { ticket, reply -> ticketAnswered(ticket, reply) },
                clock = clock,
                onCast = { handleCast(it) },
                onSig = { handleSig(it) },
                // A whole record refused: the spool's bucket is smaller than the pacer's estimate.
                onSubRecordRefused = { code, refused, _ -> subRecordRefused(code, refused) },
                pace = pace,
            )

        /**
         * SUBs [wanted], in the cap order ([SubscriptionPlan]) and in records of at most the spool's `maxScopes` entries, as
         * fast as [subPacer] lets them go (the session-set contract §11, revisions 110, 124, 125 and 128). A spool keeps no
         * per-connection count of subscriptions, so nothing here measures room: a scope the spool can't take is refused
         * (`quota`, `pow`: parked in [refusedUntil]; `rate`: held in [rateHeldUntil] for its `retryMs`), and the scopes ahead
         * of it stand. What the pacer holds back goes at a later pass, which [scheduleSubPass] wakes.
         */
        private fun subscribe(
            conn: SpoolConnection,
            wanted: List<Scope>,
        ) {
            val now = clock()
            val pending =
                SubscriptionPlan.order(wanted, planPeers).filterNot {
                    (refusedUntil[it.idHex] ?: 0L) > now || (rateHeldUntil[it.idHex] ?: Long.MIN_VALUE) > pace()
                }
            val sent =
                SubscriptionPlan.records(pending, conn.limits?.maxScopes ?: Int.MAX_VALUE).takeWhile { record ->
                    paced(conn, record)
                }
            if (sent.isNotEmpty()) subPacer.endPass()
        }

        /** [record] sent if the pacer lets it go now; else the next pass is scheduled. False when it didn't go. */
        private fun paced(
            conn: SpoolConnection,
            record: List<Scope>,
        ): Boolean {
            val wait = subPacer.take(record.size)
            if (wait != null) scheduleSubPass(wait)
            return wait == null && sendSub(conn, record)
        }

        /** Sends one `sub` record of [record]. False when it couldn't go, and the connection was ended for it. */
        private fun sendSub(
            conn: SpoolConnection,
            record: List<Scope>,
        ): Boolean {
            val subs =
                record.map { scope ->
                    if (scope.idHex in stampDemanded) subSentUnderDemand.add(scope.idHex) else subSentUnderDemand.remove(scope.idHex)
                    val pow = stampFor(scope, conn.powBits, sub = true)
                    if (pow != null) stampedSubs.add(scope.idHex) else stampedSubs.remove(scope.idHex)
                    ScopeSub(scope = scope.id, bounds = declaredBounds(scope, conn), pow = pow)
                }
            val sent = conn.sub(subs)
            // A SUB the record layer refused to send is a spool advertising a `maxRecord` too small to
            // carry it — and then too small to carry any blob either. Without this the relay reads as
            // connected forever while subscribing to nothing.
            if (!sent && conn.isOpen) conn.abort(SpoolErrCode.TOO_LARGE)
            if (sent) retireFault(SpoolErrCode.TOO_LARGE)
            return sent
        }

        /** Wakes the worker for another `sub` pass in [delayMs], unless one is already scheduled. */
        private fun scheduleSubPass(delayMs: Long) {
            val host = this@ScopeSync.session ?: return
            // The earliest deadline wins: a later one waits behind it, a sooner one replaces it.
            subPass.schedule(pace() + delayMs) {
                host.launch {
                    delay(delayMs)
                    wake()
                }
            }
        }

        /**
         * Drops a carried fault (see [carriedFault]) once the condition behind it is demonstrably over:
         * a SUB that went through retires `too_large`, an answered request retires `unresponsive`.
         */
        private fun retireFault(fault: String) {
            if (carriedFault != fault) return
            carriedFault = null
            if (lastError == fault) lastError = null
        }

        /**
         * How [conn]'s HELLO speaks of the commons [scope] (C-7.4-17): by its tag in `rooms`, as the one room a spool
         * that predates `rooms` advertises, or not at all. Absent before any HELLO, and for any other scope.
         */
        private fun advertOf(
            scope: Scope,
            conn: SpoolConnection?,
        ): CommonsAdvert = scope.commonsTag?.let { conn?.adverts?.advertFor(it) } ?: CommonsAdvert.Absent

        /**
         * The scopes this worker carries: every scope that belongs at this relay ([Scope.belongsAt]), minus a
         * commons its HELLO does not advertise (C-7.4-11) — a SUB for it there would read as an unknown scope and
         * meet the §6.4 creation gates (PoW, the new-scope bucket) for a room that does not exist — and minus a
         * commons this spool has shown it no longer runs ([staleCommons]), but for the one look a new connection
         * takes at it ([reprobing]).
         */
        private fun mine(
            all: List<Scope>,
            conn: SpoolConnection?,
        ): List<Scope> =
            all.filter {
                it.belongsAt(url) &&
                    (it.commonsId == null || (advertOf(it, conn).info != null && (it.idHex !in staleCommons || it.idHex in reprobing)))
            }

        /**
         * The joined commons bound here that this spool does not run, by conversation id: one its answers marked
         * stale ([markStale]), or any a completed HELLO does not advertise — its tag missing from `rooms`, or no room
         * advertised at all (C-7.4-17).
         */
        private fun staleRooms(all: List<Scope>): Set<String> {
            val conn = connection?.takeIf { it.isReady }
            return all
                .filter {
                    it.commonsId != null &&
                        it.belongsAt(url) &&
                        ((conn != null && advertOf(it, conn).info == null) || it.idHex in staleCommons)
                }.mapNotNullTo(HashSet()) { it.commonsId }
        }

        /** The joined commons bound here that this spool runs, by conversation id, each with its own advertisement. */
        private fun advertisedRooms(all: List<Scope>): Map<String, SpoolCommonsInfo> {
            val conn = connection?.takeIf { it.isReady } ?: return emptyMap()
            return all
                .filter { it.belongsAt(url) && it.idHex !in staleCommons }
                .mapNotNull { scope -> scope.commonsId?.let { room -> advertOf(scope, conn).info?.let { room to it } } }
                .toMap()
        }

        /**
         * A commons this spool answered as no commons (§7.4): its DIGEST echoed what we declared rather than the
         * bounds its HELLO pinned (S-7.4-2), or it asked a creation gate of us (S-7.4-3). Either way the invite we
         * hold is not the one this spool runs — the operator rotated it.
         */
        private fun markStale(scope: Scope) {
            reprobing.remove(scope.idHex)
            if (staleCommons.add(scope.idHex)) {
                log("${SpoolUrl.host(url)}: ${scope.label} is no longer run there: the invite changed")
            }
            wake()
        }

        /** A stale commons whose probe this spool answered as the room it runs: the operator fixed the slip. */
        private fun clearStale(scope: Scope) {
            reprobing.remove(scope.idHex)
            if (staleCommons.remove(scope.idHex)) {
                log("${SpoolUrl.host(url)}: ${scope.label} is run there again")
                wake()
            }
        }

        /**
         * The `ttlMs` a commons SUB declares: the HELLO's, one millisecond short. The spool running the room
         * substitutes its pinned bounds (S-7.4-2), so its DIGEST echoes the HELLO's own; a stale id is an
         * ordinary scope that applies what we declared, and echoes this. [markStale] reads the difference.
         */
        private fun probeTtl(advertised: SpoolCommonsInfo): Long =
            if (advertised.ttlMs > PROBE_SHORTFALL_MS) advertised.ttlMs - PROBE_SHORTFALL_MS else advertised.ttlMs

        /**
         * Whether [digest], the answer to a commons SUB, came from a spool that does not run that room: anything but the
         * TTL its HELLO pinned (S-7.4-2) is what an ordinary scope applying our [probeTtl] echoes. Only a spool that
         * predates `rooms` is judged this way ([CommonsAdvert.Sole]): one that lists the room by its tag has said so
         * already. No verdict with a TTL too short to probe.
         */
        private fun answeredAsNoCommons(
            scope: Scope,
            digest: SpoolDigest,
        ): Boolean {
            val advertised = (advertOf(scope, connection) as? CommonsAdvert.Sole)?.info ?: return false
            return advertised.ttlMs > PROBE_SHORTFALL_MS && digest.bounds.ttlMs != advertised.ttlMs
        }

        /**
         * What we declare at SUB. For a commons the spool ignores the declaration and pins its own (§7.4),
         * so we declare what its HELLO advertised for the room — then [SpoolConnection.inboundCap] and the pinned
         * truth agree and no honest event is dropped as oversize. At a spool that predates `rooms` the TTL goes a
         * millisecond short: the probe that tells the room from a stale id ([probeTtl]).
         */
        private fun declaredBounds(
            scope: Scope,
            conn: SpoolConnection,
        ): ScopeBounds =
            when (val advert = advertOf(scope, conn)) {
                is CommonsAdvert.Listed -> advert.info.let { ScopeBounds(it.maxFrames, it.ttlMs, it.maxBlob) }
                is CommonsAdvert.Sole -> advert.info.let { ScopeBounds(it.maxFrames, probeTtl(it), it.maxBlob) }
                CommonsAdvert.Absent -> scope.bounds
            }

        /** The bounds to size against: the spool's pinned truth for a commons once a DIGEST has said, else what we declared. */
        private fun boundsFor(scope: Scope): ScopeBounds =
            if (scope.commonsId !=
                null
            ) {
                pinnedBounds[scope.idHex] ?: scope.bounds
            } else {
                scope.bounds
            }

        /** One [healAll] round, timed when the tick is due, marked [healing] from its start to its end ([idle]). */
        private suspend fun healRound(conn: SpoolConnection) {
            healing.set(true)
            try {
                healAll(conn, timed = tickDue.getAndSet(false))
            } finally {
                healing.set(false)
            }
        }

        /**
         * One round: presence and subscriptions every time, then a heal for each scope that is dirty — or
         * every scope when [timed] (the 60 s tick) or when local custody moved. The marks are drained
         * BEFORE the custody read: a mark that lands after the drain keeps its token in the conflated wake
         * channel and is read next round; one that lands before it is covered by this read.
         */
        private suspend fun healAll(
            conn: SpoolConnection,
            timed: Boolean,
        ) {
            republishPresence() // every round, and the tick is one: that is what lets a stamp lapse out of the present set
            if (conn.answered) retireFault(SpoolConnection.UNRESPONSIVE)
            val current = mine(scopes, conn)
            // Sub-before-use is per connection, and the scope table changes as sessions are established.
            subscribe(conn, current.filterNot { conn.isSubscribed(it.idHex) })
            val all = allDirty.getAndSet(false) || timed
            val due = if (all) current.onEach { dirty.remove(it.idHex) } else current.filter { dirty.remove(it.idHex) }
            if (due.isEmpty()) {
                flushAccounted() // a table change queues a scope's forget with nothing to heal
                return
            }
            // Our own `pqkeys` first, re-wrapped and stored before anything in the round pushes (C-4.4-17).
            val pq = ownPqKeysFor(due)
            // Our held re-seals, for their peers' live DM scopes (C-4.4-19).
            val resealed = resealsFor(due)
            // One custody read serves every scope in the round (it used to be one per scope per round —
            // a full table decode, four times a minute, converged or not).
            val custody = store.liveFrames(clock())
            // A frame one scope delivered this round, with a final outcome (custody kept these exact bytes), is held for the
            // round's later scopes (the session-set contract §11, revision 101): under the fan-out a pair's frame sits in
            // each of its scopes, and the one custody read predates the delivery, so each scope would pull it again. Laid
            // over the read, it seals to the later scope's own blob id, so only that frame's bytes match (id and signature).
            val delivered = ArrayList<CarriedFrame>()
            roundDelivered.set(delivered)
            try {
                due.forEach { scope ->
                    val seen = synchronized(delivered) { delivered.toList() }
                    val frames = if (seen.isEmpty()) custody else custody + seen
                    heal(conn, scope, frames, timed, listOfNotNull(pq[scope.idHex]) + resealed[scope.idHex].orEmpty())
                }
            } finally {
                roundDelivered.set(null)
            }
            flushAccounted()
            flushReseals()
            copies.flush()
        }

        /**
         * Our held re-seals for this round, by the due scopes they count as held in (C-4.4-19): each peer's live DM scopes
         * only — never a retiring one, a pair scope or a commons — and in each only the re-seals sealed under the root it
         * derives from, still inside its TTL (C-9.2-1); in a set peer's scopes, every re-seal sealed under a session still
         * held, in each of them (the session-set contract §11, revision 100). Before that, once per held peer: an entry whose
         * root the session has moved past goes ([dmScopeOf]), or, for a set peer, whose session left the set
         * ([heldRootTags]); and one whose DM's row is ticked ([ackedAmong]) or gone ([existingAmong]). A peer
         * whose rows could not be read keeps its entries and has none folded this round. Empty when nothing is held for a
         * due scope's peer.
         */
        private suspend fun resealsFor(due: List<Scope>): Map<String, List<CarriedFrame>> {
            val held = reseals.peers()
            if (held.isEmpty()) return emptyMap()
            val into = due.mapNotNull { scope -> scope.peerId?.takeIf { it in held && liveDmScopeOf(scope, it) }?.let { scope to it } }
            if (into.isEmpty()) return emptyMap()
            val now = clock()
            val unread = HashSet<String>()
            for (peer in into.mapTo(HashSet()) { it.second }) {
                // A set peer's entries last while their session is held (relay-reroot rule 3 by session); a classical
                // peer's while its root derives their scope.
                val tags = runCatchingUnlessCancelled { heldRootTags(peer) }
                when {
                    // Unread: nothing of this peer's is served unpruned this round, as a failed row read does.
                    tags.isFailure -> unread += peer

                    tags.getOrNull() != null -> reseals.retainSessions(peer, checkNotNull(tags.getOrNull()))

                    else -> runCatchingUnlessCancelled { dmScopeOf(peer) }.onSuccess { reseals.retainScope(peer, it) }
                }
                if (!pruneByRows(peer)) unread += peer
            }
            return into
                .filterNot { (_, peer) -> peer in unread }
                .associate { (scope, peer) ->
                    scope.idHex to reseals.live(peer, scope.idHex, boundsFor(scope).ttlMs, now, set = scope.set)
                }
        }

        /**
         * Drops [peer]'s held re-seals whose DM's row is ticked or gone, from one read of each per round. Both reads or
         * neither: false when they failed, which is never "acked" or "row gone", so the entries stay and sit this round out
         * rather than be pushed on a guess.
         */
        private suspend fun pruneByRows(peer: String): Boolean {
            val ids = reseals.ids(peer)
            if (ids.isEmpty()) return true
            return runCatchingUnlessCancelled { ackedAmong(peer, ids) to existingAmong(peer, ids) }
                .onSuccess { (acked, existing) -> reseals.dropAcked(peer, acked + (ids - existing)) }
                .onFailure { log("${SpoolUrl.host(url)}: re-seal rows unreadable: ${it.javaClass.simpleName}") }
                .isSuccess
        }

        /**
         * Our own `pqkeys` for this round, by the due scopes it is kept live in (C-4.4-15 to C-4.4-17; ADR 2026-11.d97g, the
         * pqxdh contract §5): each DM or pair scope, never a retiring one, whose peer's pinned profile carries `CAP_PQ`. The
         * wrapper is asked for once, with the smallest TTL among them, so it is re-wrapped and stored before any of them
         * pushes. Empty when none takes it, or there is none to give; a failure to sign or store one is that too, and the
         * next round asks again.
         */
        private suspend fun ownPqKeysFor(due: List<Scope>): Map<String, CarriedFrame> =
            runCatchingUnlessCancelled {
                val into = due.filter { scope -> !scope.retiring && scope.peerId?.let { pqCapable(it) } == true }
                if (into.isEmpty()) return@runCatchingUnlessCancelled emptyMap()
                val own = ownPqKeys(into.minOf { boundsFor(it).ttlMs }) ?: return@runCatchingUnlessCancelled emptyMap()
                into.associate { it.idHex to own }
            }.getOrElse { e ->
                log("${SpoolUrl.host(url)}: no post-quantum keys this round: ${e.javaClass.simpleName}")
                emptyMap()
            }

        /** §9.1: one scope's heal round against this spool. A no-op while the two digests agree. */
        private suspend fun heal(
            conn: SpoolConnection,
            scope: Scope,
            custody: List<CarriedFrame>,
            timed: Boolean,
            extra: List<CarriedFrame>,
        ) = round.withLock { healLocked(conn, scope, custody, timed, extra) }

        private suspend fun healLocked(
            conn: SpoolConnection,
            scope: Scope,
            custody: List<CarriedFrame>,
            timed: Boolean,
            extra: List<CarriedFrame>,
        ) {
            // The round's custody read serves both halves: the frames, and the attachments they
            // reference. Attachments are healed even when the frame digests already agree — they are
            // outside the digest by design (§6.5), so it can never signal them.
            val frames = if (scope.commonsId != null) commonsFrames(scope.commonsId, custody) else custody
            val dead = if (scope.commonsId != null) tombstonesSeen[scope.idHex].orEmpty() else emptySet()
            // Our own `pqkeys` wrapper (C-4.4-17) and our held re-seals (C-4.4-19) count as held where they are kept live:
            // folded into the local digest like a custodied frame, and pushed whenever the listing lacks them. Each push
            // accounts them too ([pushMissing]), so once a re-wrap, a newer re-seal, an ack or the TTL ends one, the copy the
            // spool still lists folds as accounted and is never pulled back.
            val heldHere = held(scope, frames, extra).filterKeys { it !in dead }
            // What this scope can push now: an entry of the memo outside it has left the push set.
            sentFrames.markLeft(scope.idHex, heldHere.keys)
            // The copy count (the session-set contract §11): a frame whose places or pushes on this relay are spent, and that
            // this scope hasn't counted, is held aside. It folds only once a listing shows the spool holds it anyway (then
            // accounted, [noteCounts]), so a scope the count leaves out still reaches digest equality.
            // As [pushOne] judges it: an id the memo evicted at its cap is not free to re-push.
            val aside =
                heldHere.filter { (idHex, held) ->
                    !counts.counts(
                        scope,
                        idHex,
                        held.carried.envelope,
                        !sentFrames.wasEvicted(idHex),
                        hex(held.carried.sig),
                    )
                }
            val local = if (aside.isEmpty()) heldHere else heldHere.filterKeys { it !in aside }
            // §9.6: fold the accounted band in beside what we hold, so a scope whose spool keeps blobs our
            // custody has aged out can still reach digest equality. Never both — an id that came back into
            // custody would otherwise XOR itself out of the fold and diverge us permanently.
            val accountedHere = accountedFor(scope.idHex).filterKeys { it !in local }
            val localFold =
                ScopeCrypto.scopeDigest(local.values.map { it.blobId }) xor
                    accountedHere.values.fold(0L) { acc, contribution -> acc xor contribution }
            localDigests[scope.idHex] = localFold
            localCounts[scope.idHex] = local.size + accountedHere.size
            // Attachments follow their frames' count: a frame held aside here, and not accounted, names nothing this scope
            // should take ([ScopeCopyCount.attachmentFrames]).
            val asideSigs = aside.filterKeys { it !in accountedHere }.values.mapTo(HashSet()) { hex(it.carried.sig) }
            val attached = ScopeCopyCount.attachmentFrames(frames, asideSigs)
            val anchor = spoolDigests[scope.idHex] ?: return // the SUB hasn't been answered yet
            // A held copy whose bytes custody keeps (an exact copy held back untested, §4) folds into the digest, so equal digests
            // would never list it again: past its wait, the round lists once to pull it.
            // Only one the round could pull: not accepted on this connection, not quarantined.
            val takenHere = acceptedFor(scope.idHex)
            val quarantinedHere = synchronized(invalid) { invalid[scope.idHex]?.toSet().orEmpty() }
            val exactDue =
                heldBackDue(
                    scope.idHex,
                    heldBackFor(scope.idHex, clock()),
                ).any { it in local && it !in takenHere && it !in quarantinedHere }
            if (anchor == localFold && !exactDue) {
                // Equal digests: the spool holds every held re-seal too, whoever pushed it.
                noteListedReseals(scope, local, local.keys)
                healAttachments(conn, scope, attached, timed)
                return
            }
            reconcileListing(conn, scope, local, accountedHere, aside)
            healAttachments(conn, scope, attached, timed)
        }

        /**
         * What a listing says about the copy count: each held blob it names is counted in [scope] ([SpoolCopies.onListed]);
         * one held [aside] that the scope can't count is accounted instead, so it folds there and is never pulled. True when
         * the local view moved.
         */
        private fun noteCounts(
            scope: Scope,
            local: Map<String, Held>,
            aside: Map<String, Held>,
            spoolIds: Map<String, ByteArray>,
        ): Boolean {
            if (ScopeCopyCount.peerOf(scope) == null) return false
            var moved = false
            for ((idHex, held) in local + aside) {
                val blobId = spoolIds[idHex] ?: continue
                val env = held.carried.envelope
                val counted = counts.listed(scope, idHex, env)
                if (idHex in aside) {
                    // Moved only when the next fold differs: counted here now, or newly accounted. An id already accounted
                    // (or one the round can't change) moves nothing, or a scope whose digests stay apart would list on.
                    val accounted = !counted && account(scope.idHex, idHex, blobId, persistUntil(scope, env))
                    if (accounted) metrics.onSpoolAccounted()
                    if (counted || accounted) moved = true
                }
            }
            return moved
        }

        /**
         * §9.1's list → diff → pull → push → re-anchor, for a scope whose two digests disagree. [local] and
         * [accountedHere] are the round's own view, computed before the LIST so the diff is against what the
         * fold compared.
         */
        private suspend fun reconcileListing(
            conn: SpoolConnection,
            scope: Scope,
            local: Map<String, Held>,
            accountedHere: Map<String, Long>,
            // Held, but outside this scope's copy count: never pulled, never pushed ([noteCounts]).
            aside: Map<String, Held> = emptyMap(),
        ) {
            // The anchor this round lists against. The pump stores a newer digest off the round's lock
            // while the LIST is in flight (#322); `reanchor` writes only over this value, never over that.
            val listedAgainst = spoolDigests[scope.idHex]
            val listing = conn.list(scope.id)
            if (listing == null) {
                // Unanswered on a live connection: ask again straight away, so a spool that went quiet
                // strikes out on the connection's silent-request rule in three request timeouts, not three
                // ticks. On a closed one the answer is instant and the session is already ending — the
                // pump's completion is the wake that ends it; marking here would spin ahead of it.
                if (conn.isOpen) markDirty(scope.idHex)
                return
            }
            if (!plausible(scope, listing)) return // the tick is the retry; asking again now would only spin
            val quarantined = invalid[scope.idHex].orEmpty()
            val spoolIds = listing.blobIds.associateBy { hex(it) }
            val tombstoned = listing.tombstones.mapTo(mutableSetOf()) { hex(it) }
            val learnt =
                noteListing(scope, local, spoolIds.keys, tombstoned, accountedHere.keys, quarantined) or
                    accountAgedOut(scope, spoolIds, local, accountedHere) or
                    noteCounts(scope, local, aside, spoolIds)
            // Skip what we already processed on this connection, and what we have accounted for across
            // every connection. The scope TTL (48 h) deliberately outlives mesh custody (24 h), so a frame
            // we delivered and then swept still sits at the spool for another day: it is absent from
            // `local` forever, and without these two sets the heal round re-pulls it every tick for that
            // whole second day — silently, since `accept` short-circuits before the counters move.
            val processed = acceptedFor(scope.idHex)
            pruneHeldBack(scope.idHex, spoolIds.keys)
            noteListedReseals(scope, local, spoolIds.keys)
            val waiting = heldBackFor(scope.idHex, clock())
            // A held id past its wait is pulled again even when custody folds its bytes: an exact copy held back untested
            // (§4) has bytes custody keeps, and the `local` filter alone would leave it until custody ages them out.
            val heldDue = heldBackDue(scope.idHex, waiting)
            val wanted =
                spoolIds
                    .filterKeys {
                        (it !in local || it in heldDue) && it !in aside && it !in quarantined && it !in processed &&
                            it !in accountedHere && it !in waiting
                    }.values
                    .toList()
            val pulled = pullMissing(conn, scope, wanted)
            val pushed = pushMissing(conn, scope, local, spoolIds.keys, tombstoned, quarantined)
            // A digest that moved while the round ran outranks the listing, which may predate a blob only that
            // digest counts — one whose event we did not take. `reanchor` keeps it, and the next round needs no
            // mark of ours: `handleDigest` marked the scope when the anchor moved, after this round's drain.
            reanchor(scope, listedAgainst, spoolIds, pulled.gone, pushed)
            // A round that moved the local view — frames pulled into custody, frames pushed, a tombstone
            // learnt for a frame we hold, an accounted or quarantined id the spool no longer lists — gets
            // one more look: the local fold above predates every one of those, and
            // the next round is what shows the anchor now agrees (the status reads converged from it). A
            // round that only found ids it may not take — quarantined, parked — does not, or it would spin;
            // the tick is that case's retry, as it always was.
            if (pulled.accepted > 0 || pushed.isNotEmpty() || learnt) markDirty(scope.idHex)
        }

        /**
         * C-9.6-1 for a frame custody held when it was delivered on this connection and holds no longer: aged out at its
         * 24 h, or evicted (#366). [accepted] keeps the round from pulling it again, which is the only way C-9.6-1 would
         * meet it, so without this the blob would be neither held nor accounted, and the scope would list on every tick
         * until the next reconnect. It is accounted with the ledger expiry its delivery earned. Asked of the store's live
         * row, as C-9.6-1 is, so a frame a racing event has only just stored stays out. True when any was accounted.
         */
        private suspend fun accountAgedOut(
            scope: Scope,
            spoolIds: Map<String, ByteArray>,
            local: Map<String, Held>,
            accountedHere: Map<String, Long>,
        ): Boolean {
            val candidates =
                synchronized(custodied) {
                    custodied[scope.idHex]?.filterKeys { it in spoolIds && it !in local && it !in accountedHere }.orEmpty()
                }
            if (candidates.isEmpty()) return false
            val now = clock()
            var any = false
            for ((idHex, held) in candidates) {
                if (store.frame(held.envelopeId, now) != null) continue
                synchronized(custodied) { custodied[scope.idHex]?.remove(idHex) }
                if (account(scope.idHex, idHex, spoolIds.getValue(idHex), held.persistUntil)) {
                    metrics.onSpoolAccounted()
                    any = true
                }
            }
            return any
        }

        /** Notes that custody kept [blobIdHex]'s frame when it was delivered ([custodied]), evicting the oldest past the bound. */
        private fun rememberCustodied(
            scopeHex: String,
            blobIdHex: String,
            entry: Custodied,
        ) {
            synchronized(custodied) {
                val held = custodied.getOrPut(scopeHex) { LinkedHashMap() }
                held.remove(blobIdHex)
                held[blobIdHex] = entry
                while (held.size > BLOB_SET_MAX) held.remove(held.keys.first())
            }
        }

        /**
         * What a listing teaches about the local view, folded before the pull: the tombstones of frames we
         * hold (a commons), and the accounted and quarantined ids the spool no longer lists. True when any
         * of it changed — the local fold a round computed before the LIST is then stale, and the round
         * re-marks its scope so the next one shows the anchor agrees.
         *
         * The listing is the scope's whole live set, so it is also the only chance to notice that an
         * accounted blob finally expired at the spool. Keeping it would leave our fold carrying an id the
         * spool no longer counts — permanent divergence, mirrored. Only what was accounted BEFORE this
         * listing was taken, though: the pump accounts a live event off the round's lock, and a burst of
         * pushes landing while the LIST was in flight would otherwise be pruned as "no longer listed" the
         * moment they were accounted. The invalid set the same way: an id the spool no longer lists can
         * never be re-pulled, so its quarantine has done its work — and keeping it would deny a blob a
         * member may yet re-push clean after the garbage copy expired.
         */
        @Suppress("LongParameterList") // the listing's three sets against the round's two; a holder would only relocate them
        private suspend fun noteListing(
            scope: Scope,
            local: Map<String, Held>,
            spoolIds: Set<String>,
            tombstoned: Set<String>,
            accountedBefore: Set<String>,
            quarantined: Set<String>,
        ): Boolean {
            var learnt = false
            if (scope.commonsId != null) {
                local.keys.filter { it in tombstoned }.forEach { if (remember(tombstonesSeen, scope.idHex, it)) learnt = true }
                noteOwnProfileTombstones(scope, local, tombstoned)
            }
            if (pruneAccounted(scope.idHex, spoolIds, accountedBefore)) learnt = true
            if (pruneInvalid(scope.idHex, spoolIds, quarantined)) learnt = true
            return learnt
        }

        /**
         * Whether a listing is one a conforming spool could have sent: bounded by count, not only by the
         * record cap. A live set fits the applied `maxFrames` and the tombstones §12's `max(2 × maxFrames,
         * 1024)`, while the 128 KiB record cap alone admits ~4000 ids — enough to churn the per-scope sets
         * every round and pin this worker in pull round trips. Refused whole rather than truncated: a
         * partial view would re-anchor us on it and re-list forever. The id threshold is the worker's own
         * tracking bound, which is what makes "a listing never exceeds what the sets can hold" true by
         * construction — and why it is not our *declared* `maxFrames`, which a newer member's SUB may
         * legitimately have raised at the spool (S-6.2-2).
         */
        private fun plausible(
            scope: Scope,
            listing: SpoolReply.Listing,
        ): Boolean {
            val fits =
                listing.blobIds.size <= accountBound(scope.idHex) &&
                    listing.tombstones.size <= tombstoneBound(boundsFor(scope).maxFrames)
            if (!fits) refused(OVERLONG_LISTING)
            return fits
        }

        /**
         * Our profile was count-evicted from a busy commons (§7.4): its tombstone outlives the 12 h republish,
         * so the same bytes are refused for a day and a fresh stamp is owed now. Reported once per blob — the
         * old frame stays in custody (and so in `local`) until its own TTL, and every round would otherwise
         * ask for another stamp.
         */
        private suspend fun noteOwnProfileTombstones(
            scope: Scope,
            local: Map<String, Held>,
            tombstoned: Set<String>,
        ) {
            val fresh =
                local
                    .filter { (id, held) -> id in tombstoned && held.carried.envelope.type == FrameType.PROFILE }
                    .keys
                    .filter { remember(reportedTombstones, scope.idHex, it) }
            if (fresh.isNotEmpty()) onOwnProfileTombstoned()
        }

        /**
         * What this device pushes into a commons (§7.4): its own custodied profile — the frame that pins us
         * for every other member, kept live by the 12 h republish — and its own posts from the outbox. Never
         * custody at large: the room is not a mirror of everything this device carries.
         */
        private suspend fun commonsFrames(
            conversationId: String,
            custody: List<CarriedFrame>,
        ): List<CarriedFrame> {
            val me = selfId()
            val ownProfile = custody.filter { it.envelope.type == FrameType.PROFILE && it.envelope.senderId == me }
            return ownProfile + commons?.frames(conversationId).orEmpty()
        }

        /** Pulls the ids we lack, in `maxPull` batches (an overshoot is silently truncated, never an error). */
        private suspend fun pullMissing(
            conn: SpoolConnection,
            scope: Scope,
            ids: List<ByteArray>,
        ): Pulled {
            val gone = mutableSetOf<String>()
            var accepted = 0
            if (ids.isEmpty()) return Pulled(gone, accepted)
            val cap = (conn.limits?.maxPull ?: DEFAULT_MAX_PULL).coerceAtLeast(1)
            // A commons post pulled ahead of its author's profile in the same listing (the listing is
            // unordered) is held for one more try at the end of the round, once the profile has had its
            // chance to land — the common case for a backlog pull into a room someone else has been using.
            val deferred = mutableListOf<SpoolBlob>()
            ids.chunked(cap).forEach { batch ->
                val outcome = conn.pull(scope.id, batch) ?: return Pulled(gone, accepted)
                outcome.blobs.forEach { blob ->
                    when (accept(scope, blob.blobId, blob.data, Source.PULL)) {
                        Accept.PARKED -> deferred.add(blob)
                        Accept.DELIVERED -> accepted++
                        else -> Unit
                    }
                }
                outcome.missing.forEach { gone.add(hex(it)) }
                // An id we asked for and got an unusable answer for is quarantined, not merely dropped
                // (§9.3) — and deliberately not added to `gone`, since the spool still holds it and
                // `reanchor` must keep folding it into the digest we compare against.
                outcome.oversize.forEach { quarantine(scope, hex(it)) }
            }
            deferred.forEach { blob ->
                if (accept(scope, blob.blobId, blob.data, Source.PULL, retry = true) ==
                    Accept.DELIVERED
                ) {
                    accepted++
                }
            }
            return Pulled(gone, accepted)
        }

        /** Pushes what the spool lacks, skipping tombstones, quarantine, oversize and expired frames (§9.2). */
        private suspend fun pushMissing(
            conn: SpoolConnection,
            scope: Scope,
            local: Map<String, Held>,
            spoolIds: Set<String>,
            tombstoned: Set<String>,
            quarantined: Set<String>,
        ): List<ByteArray> {
            // A retiring scope is drained, never refilled (C-3.1-3) — but for our own unanswered reset into the
            // scope its peer is still on (C-3.1-5, ADR 2026-10.j67x).
            if (scope.retiring && scope.resetInit == null) return emptyList()
            // A scope the spool refused `quota` or `pow` is parked for pushes as for its `sub` (C-9.1-5); one held back for want of
            // a stamp, for its pushes alone.
            if (pushesHeldUntil(scope.idHex) > clock()) return emptyList()
            val me = selfId()
            val pushed = mutableListOf<ByteArray>()
            val refill =
                pushable(conn, scope, local, spoolIds, tombstoned, quarantined).filter {
                    ScopeFrames.mayRefill(it.held.carried.envelope, me, scope)
                }
            // A per-blob refusal is worth stepping over; anything else (quota, a dead socket) ends the round. A `rate` waits out
            // its hint and retries the refused blob once (S-6.4-4); a second `rate` in the round ends it.
            var rated = false
            var outcome = PushOutcome.NEXT
            for (sealing in refill) {
                outcome = pushOne(conn, scope, sealing, pushed)
                if (outcome == PushOutcome.RATED && !rated) {
                    rated = true
                    if (!rateBackoff.waiting(hex(sealing.held.blobId))) outcome = pushOne(conn, scope, sealing, pushed)
                }
                if (outcome != PushOutcome.NEXT) break
            }
            // Ended on a second `rate` with nothing taken: look again without waiting for the tick; the pacer spaces it.
            if (outcome == PushOutcome.RATED && pushed.isEmpty()) markDirty(scope.idHex)
            return pushed
        }

        /** One of [pushMissing]'s pushes: [PushOutcome.NEXT] when the round goes on, [PushOutcome.RATED] after a `rate`. */
        private suspend fun pushOne(
            conn: SpoolConnection,
            scope: Scope,
            sealing: Sealing,
            pushed: MutableList<ByteArray>,
        ): PushOutcome {
            val entry = sealing.held
            val idHex = hex(entry.blobId)
            // The copy count again, push by push: an earlier push this round may have spent the last place or push. An id
            // the memo evicted at its cap is not free to re-push.
            val free = !sentFrames.wasEvicted(idHex)
            if (!counts.counts(scope, idHex, entry.carried.envelope, free, hex(entry.carried.sig))) {
                return capped(scope, entry)
            }
            // A frame of the peer's own, pushed by us, is recorded before it goes out (ADR 2026-11.b9q8), inside the send's
            // guard ([tableGuard]): pulled back later it is our upload, not the peer's presence. Before, not after the ok, so a
            // socket that dies once the spool has stored it still leaves the record; a withheld push or a definite refusal
            // takes it back.
            val pow = stampFor(scope, conn.powBits)
            val underMark = demands.marked(scope.idHex)
            if (pow == null && underMark) return heldBack(scope)
            val peerFrame = scope.peerId != null && entry.carried.envelope.senderId == scope.peerId
            // The table as published at the send itself (the session-set contract §11): a scope dropped since the round read
            // its `due` list takes nothing, and nothing is recorded. The peer's frame is recorded as ours at the same moment,
            // in memory, so a push abandoned at the guard evicts no older entry; the ledger write follows the send.
            val upload = ownUploads.pending(scope.idHex, idHex, clock() + boundsFor(scope).ttlMs, record = peerFrame)
            val reply = conn.push(scope.id, entry.blobId, sealing.blob, pow) { tableGuard(scope, upload) }
            if (reply is SpoolReply.Withheld) return PushOutcome.STOP
            upload.settle(reply)
            val demand = demands.of(scope.idHex, reply, underMark, pow != null)
            val answer = byScope(answerOf(reply), demand, scope.idHex in resubbed)
            noteSent(sentFrames, idHex, scope, answer.counted, demand)
            if (reply is SpoolReply.Ok) return pushStored(scope, idHex, entry, free, pushed)
            if (reply !is SpoolReply.Failed ||
                (demand != StampDemand.REPEAT && stampDemand(scope.idHex, reply, pow))
            ) {
                return PushOutcome.STOP
            }
            refused(reply.code)
            return refusedPush(conn, scope, idHex, reply, answer)
        }

        /** [pushOne]'s `ok`. */
        private fun pushStored(
            scope: Scope,
            idHex: String,
            entry: Held,
            free: Boolean,
            pushed: MutableList<ByteArray>,
        ): PushOutcome {
            rateBackoff.stored(idHex)
            resubbed.remove(scope.idHex)
            pushed.add(entry.blobId)
            metrics.onSpoolPushed()
            counts.pushed(scope, idHex, entry.carried.envelope, free)
            accountUncustodied(scope, idHex, entry)
            return PushOutcome.NEXT
        }

        /**
         * Records a push or an `aput` run in [memo]: a [counted] answer, and any request a `pow` answered. A first
         * demand, or a stamp refused, is one of the id's two attempts in the hour, and the request again with a stamp
         * is the other.
         */
        private fun noteSent(
            memo: UploadMemo,
            idHex: String,
            scope: Scope,
            counted: Boolean,
            demand: StampDemand,
        ) {
            if (counted || demand != StampDemand.NONE) memo.sent(idHex, scope.idHex, shareOf(scope))
            if (demand == StampDemand.FIRST || demand == StampDemand.STALE) memo.retry(idHex)
        }

        /** What a refused push does next, by its kind. */
        private suspend fun refusedPush(
            conn: SpoolConnection,
            scope: Scope,
            idHex: String,
            reply: SpoolReply.Failed,
            answer: PushAnswer,
        ): PushOutcome =
            when (answer) {
                PushAnswer.RATE -> {
                    rateBackoff.rated(idHex, reply.retryMs)
                    survivable(scope, reply)
                    PushOutcome.RATED
                }

                PushAnswer.BLOB -> {
                    PushOutcome.NEXT
                }

                PushAnswer.RESUB -> {
                    resubscribe(conn, scope)
                    PushOutcome.STOP
                }

                // `quota` and `pow` park in [survivable]; everything else about the scope parks at the floor.
                PushAnswer.COME_BACK -> {
                    survivable(scope, reply)
                    PushOutcome.STOP
                }

                else -> {
                    parkAndFree(scope)
                    PushOutcome.STOP
                }
            }

        /**
         * Parks [scope] at the floor for an answer about the scope, and frees what it holds there in
         * the memo of what was sent: the park, not the hour, is that answer's bound, and the memo
         * still lets each id go only twice in its hour.
         */
        private fun parkAndFree(scope: Scope) {
            park(scope.idHex, null)
            sentFrames.forget(scope.idHex)
            sentAttachments.forget(scope.idHex)
        }

        /** A `not_subscribed`: the scope's subscription is un-marked and its next digest counts as its first, once. */
        private fun resubscribe(
            conn: SpoolConnection,
            scope: Scope,
        ) {
            resubbed += scope.idHex
            digestSeen.remove(scope.idHex)
            conn.retainSubscriptions(scopes.mapTo(HashSet()) { it.idHex } + leavePinned.keys - scope.idHex)
            markDirty(scope.idHex)
        }

        /** A scope's share of what this relay was sent: its peer, the roster tier together, its group or its commons. */
        private fun shareOf(scope: Scope): String {
            val peer = scope.peerId
            return when {
                scope.commonsId != null -> "c:${scope.commonsId}"
                scope.groupId != null -> "g:${scope.groupId}"
                peer == null -> scope.idHex
                peer in planPeers.roster && planPeers.accepted?.contains(peer) != true -> "roster"
                else -> "p:$peer"
            }
        }

        /** A push the copy count spent here ([pushOne]): a held re-seal is settled at this scope (revision 137 item 1). */
        private fun capped(
            scope: Scope,
            entry: Held,
        ): PushOutcome {
            metrics.onSpoolCopyCapped()
            val peer = scope.peerId ?: return PushOutcome.NEXT
            if (entry.accountOnPush && entry.carried.envelope.type != FrameType.PQKEYS) resealPushed(peer, entry.carried, url, scope)
            return PushOutcome.NEXT
        }

        /**
         * A held re-seal of ours the spool already lists (the peer, or another of our relays' rounds, pushed the same bytes
         * first): taken there as surely as by our own push, so it is accounted and told to the hold ([accountUncustodied]),
         * and its restart mark can clear once every relay of the placement lists or took it. Read off a listing, or off
         * digests that already agree, which say the spool holds every blob [local] does.
         */
        private fun noteListedReseals(
            scope: Scope,
            local: Map<String, Held>,
            spoolIds: Set<String>,
        ) {
            for ((idHex, entry) in local) {
                if (entry.accountOnPush && entry.carried.envelope.type != FrameType.PQKEYS && idHex in spoolIds) {
                    accountUncustodied(scope, idHex, entry)
                }
            }
        }

        /**
         * Accounts a pushed [entry] custody does not keep ([Held.accountOnPush]): our own `pqkeys` wrapper (C-4.4-17) or a
         * held re-seal (C-4.4-19). Each is held only while it is current, so accounted as it goes in (§9.6, as a direct push
         * is) it folds as accounted once a re-wrap, a newer re-seal, an ack or its TTL ends it, and is never pulled back. A
         * re-seal's push is also told to the hold, whose bounds evict a pushed entry first. Any other frame is custody's,
         * and left alone.
         */
        private fun accountUncustodied(
            scope: Scope,
            idHex: String,
            entry: Held,
        ) {
            if (!entry.accountOnPush) return
            val env = entry.carried.envelope
            if (account(scope.idHex, idHex, entry.blobId, persistUntil(scope, env))) metrics.onSpoolAccounted()
            val peer = scope.peerId
            if (env.type != FrameType.PQKEYS && peer != null) resealPushed(peer, entry.carried, url, scope)
        }

        /** The frames this spool lacks and will accept: not held, not tombstoned, not quarantined, live, in size. */
        private fun pushable(
            conn: SpoolConnection,
            scope: Scope,
            local: Map<String, Held>,
            spoolIds: Set<String>,
            tombstoned: Set<String>,
            quarantined: Set<String>,
        ): List<Sealing> {
            // The tighter of the two, not the spool's: pushing past the bound we declared at SUB is wrong
            // whatever the spool says it would accept.
            val bounds = boundsFor(scope)
            val maxBlob = minOf(conn.limits?.maxBlob ?: Int.MAX_VALUE, bounds.maxBlob)
            val now = clock()
            return local
                .filterKeys {
                    it !in spoolIds && it !in tombstoned && it !in quarantined && !sentFrames.holds(it) && !rateBackoff.waiting(it)
                }.values
                .filterNot { ScopeFrames.deadOnArrival(it.carried.envelope, bounds.ttlMs, now) }
                .map { Sealing(it, ScopeFrames.seal(scope, it.carried.sig, it.carried.signed).blob) }
                .filter { it.blob.size <= maxBlob }
        }

        /**
         * The §9.4 exception (C-9.4-3, ADR 2026-09.y5f3): one frame this device does **not** custody, sealed
         * into each of [targets] this worker carries and pushed now. The frame is then *accounted* (§9.6) and
         * folded into the anchor exactly as a round's own push would be, so the next round neither re-pulls
         * it — into custody and onto the radios, the cost this path exists to avoid — nor lists on its
         * account. Every gate a round applies still applies: the §4.4 frame-set rule, the outward
         * dead-on-arrival guard, the size bound, a retiring scope. Returns whether any scope accepted it.
         */
        suspend fun pushDirect(
            targets: List<Scope>,
            env: RelayEnvelope,
            wire: WireEnvelope,
            // False for a group leave, whose scope has left the table by design ([pushLeave]); true for a pair's frame.
            tableOnly: Boolean = true,
        ): Boolean =
            round.withLock {
                val conn = connection ?: return@withLock false
                val me = selfId()
                var any = false
                for (scope in mine(targets, conn)) {
                    if (pushDirectInto(conn, scope, me, env, wire, tableOnly)) {
                        any = true
                        // The next round folds the accounted band into the local digest, so the status reads
                        // converged now rather than at the 60 s tick — no LIST, the anchor already matches.
                        markDirty(scope.idHex)
                    }
                }
                flushAccounted()
                copies.flush()
                any
            }

        /** One scope's share of [pushDirect]: every gate a round's push meets, then the push and its accounting. */
        @Suppress("LongParameterList") // [pushDirect]'s inputs, and whether the table gates it
        private suspend fun pushDirectInto(
            conn: SpoolConnection,
            scope: Scope,
            me: String,
            env: RelayEnvelope,
            wire: WireEnvelope,
            tableOnly: Boolean,
        ): Boolean {
            val sealed = directSealed(conn, scope, me, env, wire) ?: return false
            // The copy count, as a round's push meets it ([SpoolCopies]), an id the memo evicted not free.
            val free = !sentFrames.wasEvicted(hex(sealed.blobId))
            if (!counts.counts(scope, hex(sealed.blobId), env, free)) {
                metrics.onSpoolCopyCapped()
                return false
            }
            val pow = stampFor(scope, conn.powBits)
            val underMark = demands.marked(scope.idHex)
            if (pow == null && underMark) {
                heldBack(scope)
                return false
            }
            // As [pushOne]: the table at the send itself, but for a leave, whose scope has left it by design.
            val reply = conn.push(scope.id, sealed.blobId, sealed.blob, pow) { !tableOnly || inTable(scope) }
            // Withheld: nothing went, so nothing is counted, memoised or answered.
            if (reply is SpoolReply.Withheld) return false
            val demand = demands.of(scope.idHex, reply, underMark, pow != null)
            noteSent(sentFrames, hex(sealed.blobId), scope, byScope(answerOf(reply), demand, scope.idHex in resubbed).counted, demand)
            // The first demand is answered at once, with the stamp: the mark now holds, so this goes once. Its SUBs carry one too,
            // as after a round's push.
            if (demand == StampDemand.FIRST && reply is SpoolReply.Failed) {
                stampDemand(scope.idHex, reply, pow)
                return pushDirectInto(conn, scope, me, env, wire, tableOnly)
            }
            if (reply is SpoolReply.Failed) directRefused(scope, reply, pow, demand)
            if (reply !is SpoolReply.Ok) return false
            counts.pushed(scope, hex(sealed.blobId), env, free)
            if (account(scope.idHex, hex(sealed.blobId), sealed.blobId, persistUntil(scope, env))) metrics.onSpoolAccounted()
            // Fold into the anchor only where one exists — before the SUB is answered there is nothing to
            // fold into, and inventing one would be a digest the spool never sent.
            spoolDigests.computeIfPresent(scope.idHex) { _, fold -> fold xor ScopeCrypto.fnv64(sealed.blobId) }
            spoolCounts.computeIfPresent(scope.idHex) { _, count -> count + 1 }
            metrics.onSpoolPushed()
            return true
        }

        /** [pushDirectInto]'s gates before the stamp: the sealed frame, or null when it doesn't go into [scope] here. */
        private fun directSealed(
            conn: SpoolConnection,
            scope: Scope,
            me: String,
            env: RelayEnvelope,
            wire: WireEnvelope,
        ): ScopeFrames.Sealed? {
            if (scope.retiring || !conn.isSubscribed(scope.idHex) || pushesHeldUntil(scope.idHex) > clock()) return null
            if (!ScopeFrames.eligibleFor(env, me, scope)) return null
            val bounds = boundsFor(scope)
            if (ScopeFrames.deadOnArrival(env, bounds.ttlMs, clock())) return null
            val sealed = ScopeFrames.seal(scope, wire.sig, wire.signed)
            return sealed.takeIf { it.blob.size <= minOf(conn.limits?.maxBlob ?: Int.MAX_VALUE, bounds.maxBlob) }
        }

        /** A refused [pushDirectInto]: as a round's push reads it, a scope's answer parks it there. */
        private fun directRefused(
            scope: Scope,
            reply: SpoolReply.Failed,
            pow: PowStamp?,
            demand: StampDemand,
        ) {
            if (demand != StampDemand.REPEAT) stampDemand(scope.idHex, reply, pow)
            refused(reply.code)
            when (byScope(answerOf(reply), demand, scope.idHex in resubbed)) {
                PushAnswer.PARK -> parkAndFree(scope)
                PushAnswer.COME_BACK -> park(scope.idHex, reply.retryMs)
                else -> Unit
            }
        }

        /**
         * Whether the rest of this round is worth attempting after a refused PUSH. A rate limit is worth
         * waiting out (the spool disconnects a persistent offender, so we spend the hint rather than the
         * strike budget), and drains the `sub` pacer's estimate too. A `quota` or `pow` the spool meant (a demanded stamp
         * is answered before this) parks [scope] as a refused `sub` does (C-9.1-5; the session-set contract §11, revisions
         * 124 and 125), and ends this scope's round.
         */
        private suspend fun survivable(
            scope: Scope,
            reply: SpoolReply.Failed,
        ): Boolean =
            when (reply.code) {
                SpoolErrCode.RATE -> {
                    subPacer.onRate(record = false)
                    delay(maxOf(reply.retryMs?.coerceIn(0L, MAX_RATE_WAIT_MS) ?: MAX_RATE_WAIT_MS, RateBackoff.FIRST_STEP_MS))
                    true
                }

                SpoolErrCode.QUOTA, SpoolErrCode.POW -> {
                    park(scope.idHex, reply.retryMs)
                    false
                }

                SpoolErrCode.TOMBSTONED, SpoolErrCode.TOO_LARGE, SpoolErrCode.BAD_ID -> {
                    true
                }

                // per-blob, not fatal
                else -> {
                    false
                }
            }

        /**
         * Re-anchor after a heal round without a second round trip: the spool's live set, minus the ids it
         * reported gone, plus what we pushed. Exact because the digest is an XOR fold of per-id hashes —
         * and an unsolicited `digest` overwrites it the moment the spool knows better.
         *
         * Written only over [listedAgainst], the anchor the round held when it sent the LIST (#322). The pump
         * stores digests off the round's lock, so one that lands while the LIST is in flight is newer than
         * the listing: overwriting it would leave the anchor equal to our fold over a blob the spool holds
         * and we never listed, and no later round — the tick included — would list again. A session that
         * ended, or a scope that left, cleared the anchor; that is not re-created either. When the round's
         * fold is not written, the anchor and the count stay the newer writer's.
         */
        private fun reanchor(
            scope: Scope,
            listedAgainst: Long?,
            spoolIds: Map<String, ByteArray>,
            gone: Set<String>,
            pushed: List<ByteArray>,
        ) {
            val remaining = spoolIds.filterKeys { it !in gone }.values
            var fold = ScopeCrypto.scopeDigest(remaining)
            pushed.forEach { fold = fold xor ScopeCrypto.fnv64(it) }
            if (listedAgainst == null || !spoolDigests.replace(scope.idHex, listedAgainst, fold)) return
            // Not under the set: a digest landing between the two writes leaves its anchor with our count. That
            // costs the status a stale count and, at worst, one more round when the spool repeats the digest
            // (`grew`), so the two stay separate maps.
            spoolCounts[scope.idHex] = remaining.size + pushed.size
        }

        /**
         * §9.5: fetch the attachments this scope's frames reference and we lack, and refill the ones we
         * hold and the spool lacks. Bounded per round so one 8 MiB image cannot starve every other
         * scope on this connection.
         *
         * Gated on the spool advertising the §7.3 limits. That gate is mechanical, not cosmetic: a spool
         * without attachment support *skips* an unknown record without answering, so an optimistic
         * `ahave` would sit until the 30 s request timeout — once per attachment, per scope, per round.
         */
        private suspend fun healAttachments(
            conn: SpoolConnection,
            scope: Scope,
            frames: List<CarriedFrame>,
            timed: Boolean,
        ) {
            val blobStore = blobs ?: return
            if (conn.limits?.attachments != true) return
            // S-7.4-5: a spool answers attachment records naming a room `err malformed` unless its HELLO said so for it.
            if (scope.commonsId != null && advertOf(scope, conn).info?.attach != true) return
            val (candidates, fetchOnly) = attachmentCandidates(scope, frames, timed, blobStore)
            var handled = 0
            var pending = 0
            for ((ref, aHashBytes) in candidates) {
                if (handled == ATTACHMENTS_PER_ROUND) {
                    pending++
                    continue
                }
                val mine = blobStore.has(ref.aHash)
                val passed = passLocally(conn, scope, ref, mine, blobStore, theirs = ref.aHash in fetchOnly)
                if (passed != null) {
                    pending += passed.owed
                } else {
                    handled++
                    // A dead socket ends the round; there is nothing useful to try against it.
                    val done = exchangeAttachment(conn, scope, ref, aHashBytes, mine, ref.aHash in fetchOnly, blobStore) ?: return
                    if (!settledAfter(conn, scope, ref.aHash, mine, done)) pending++
                }
            }
            // Something is still in flight or still owed: look again on the old reconcile's cadence rather
            // than the tick's, and only for this scope. A settled scope schedules nothing.
            if (pending > 0) scheduleAttachmentRetry(scope)
        }

        /**
         * The attachments a round may work for [scope], newest of each kind first and at most [ATTACHMENT_SCAN_PER_ROUND],
         * with the hashes among them that are only ever fetched: ours from [frames], and — in a commons — every other
         * member's from our record of the room (C-7.4-6: each member pushes its own). Quarantined and settled ones are
         * left out of both, the room's read included, so its limit counts live candidates.
         *
         * So is one of [frames]' we lack and hold back as a message request's (#282, [ScopeBlobs.held]), silently: it is
         * neither pending, which would schedule a retry nobody acts on, nor settled, which would keep it from the round
         * after the acceptance — the next round fetches it then.
         */
        private suspend fun attachmentCandidates(
            scope: Scope,
            frames: List<CarriedFrame>,
            timed: Boolean,
            blobStore: ScopeBlobs,
        ): Pair<List<Pair<ScopeAttachments.Ref, ByteArray>>, Set<String>> {
            val refs = ScopeAttachments.references(frames, scope, selfId())
            val skip =
                quarantinedAttachments(scope) + settledAttachmentsFor(scope, recheckOlder = timed) + provedFor(scope, refs)
            // A request's scope alone may hold any: one question per round, then one per attachment it names.
            val request = (scope.peerId ?: scope.groupId)?.takeUnless { blobStore.accepted(it) }
            val ours =
                refs.filterNot { ref ->
                    request != null && ref.aHash !in skip && !blobStore.has(ref.aHash) && blobStore.held(ref.aHash, request)
                }
            val theirs = scope.commonsId?.let { commonsTheirs(scope, it, ours, skip) }.orEmpty()
            val candidates =
                (ours + theirs)
                    .filterNot { it.aHash in skip }
                    .mapNotNull { ref -> ScopeAttachments.hashBytes(ref.aHash)?.let { ref to it } }
                    .take(ATTACHMENT_SCAN_PER_ROUND)
            return candidates to theirs.mapTo(HashSet()) { it.aHash }
        }

        /**
         * One attachment's round trip: `ahave`, then the push of one we hold or the fetch of one we lack. True when it is
         * done with, null when the socket died. Someone else's commons attachment the spool still lacks past
         * [ABSENT_GRACE_MS] counts as done too ([fetchOnly]): the room's relay is its only way here and its author may
         * never put it (uploads locked, over its `am`, gone), so asking every 15 s would only spend round trips, and the
         * timed recheck asks again. A fresh post keeps the short retry — its author's chunks are usually on their way.
         */
        @Suppress("LongParameterList") // the round trip's inputs, threaded once from the loop
        private suspend fun exchangeAttachment(
            conn: SpoolConnection,
            scope: Scope,
            ref: ScopeAttachments.Ref,
            aHashBytes: ByteArray,
            mine: Boolean,
            fetchOnly: Boolean,
            blobStore: ScopeBlobs,
        ): Boolean? {
            val aid = ScopeCrypto.attachmentId(scope.keys, scope.id, aHashBytes)
            // The copy count (the session-set contract §11): at most [SpoolCopies.MAX_PLACES] of the peer's scopes per relay
            // take an attachment we hold. One with no place left here is settled unasked, and looked at again on the timed
            // recheck, after which a heard loss may have freed the new session's scope.
            if (mine && !counts.attachmentMayPush(scope, ref.aHash, hex(aid))) {
                metrics.onSpoolCopyCapped()
                return true
            }
            val presence = conn.ahave(scope.id, aid) ?: return null
            if (mine) return pushAttachment(conn, scope, ref, aid, aHashBytes, presence, blobStore)
            return fetchAttachment(conn, scope, ref, aid, presence, blobStore) ||
                (fetchOnly && presence.total <= 0 && clock() - ref.sentAt > ABSENT_GRACE_MS)
        }

        /**
         * The attachments other members' posts in the commons [conversationId] name and this device lacks, inside the
         * room's pinned window (spec §7.4). A received post is never held, so they come from its rows rather than from
         * a frame; one of [ours] (a hash both sides posted) stays ours, to push. [skip] (settled, quarantined) is left
         * out in the read itself, so its limit counts only what this round could act on.
         */
        private suspend fun commonsTheirs(
            scope: Scope,
            conversationId: String,
            ours: List<ScopeAttachments.Ref>,
            skip: Set<String>,
        ): List<ScopeAttachments.Ref> {
            val store = commons ?: return emptyList()
            val own = ours.mapTo(HashSet()) { it.aHash }
            return store
                .attachmentRefs(
                    conversationId,
                    selfId(),
                    since = clock() - boundsFor(scope).ttlMs,
                    skip = skip + own,
                    limit = ATTACHMENT_SCAN_PER_ROUND,
                ).filterNot { it.aHash in own }
        }

        /**
         * Whether a round can pass [ref] by without a round trip — decided *before* the `ahave`, which is what
         * makes both gates free: no round trip at all this round, not merely no chunks, and none of the
         * round-trip budget, so neither can starve an attachment that does need one. Null when it needs one.
         *
         * - **Refused** (#109): a photo our own screening refused and dropped is not fetched back only to be
         *   dropped again (the radios skip it the same way). Settled like a fetched one, so it leaves the scan
         *   window until the timed recheck asks again.
         * - **Proved**: an attachment we hold whose DM recipient provably holds the bytes (C-9.5-6's exception): no
         *   `ahave`, no `aput`, settled for good in [provedUploads], which no timed recheck ages out — the peers parting
         *   changes nothing, so it goes ahead of the gates that might otherwise owe it a later look.
         * - **Held for proof**: ours, on a connection that may not take this phone's uploads, while its DM recipient is
         *   still answering the holder query ([holdsForProof]): deferred, owed a look, and not yet locked — locking it
         *   would wake the ticket refresher for an upload the proof may yet spare. The round's end lets it lock.
         * - **Locked** (C-7.6-24): ours to push, on a connection that may not take this phone's uploads ([uploadsOn]):
         *   no `ahave`, no `aput`, and no retry — settled until a files ticket is accepted here. Fetching is never
         *   locked, so an attachment we lack goes on to the round trip as before.
         * - **Too large** (C-7.6-32): ours to push, over the chunks this connection's files ticket admits ([tooLargeFor]):
         *   no `ahave`, no `aput`, settled until a files ticket is accepted here. It locks nothing else.
         * - **Deferred**: the radios are still carrying an attachment we hold, so its push waits (§9.5).
         * - **Landed**: someone else's commons attachment ([theirs]) that arrived since the room's rows were read — never
         *   ours to push (C-7.4-6), and nothing left to fetch.
         */
        @Suppress("LongParameterList") // the gates' inputs: the attachment, whose it is, and where it would go
        private suspend fun passLocally(
            conn: SpoolConnection,
            scope: Scope,
            ref: ScopeAttachments.Ref,
            mine: Boolean,
            blobStore: ScopeBlobs,
            theirs: Boolean = false,
        ): LocalPass? =
            when {
                mine && theirs -> {
                    LocalPass.LANDED
                }

                !mine && blobStore.refused(ref.aHash) -> {
                    metrics.onSpoolAttachmentRefused()
                    settleAttachment(scope, ref.aHash)
                    LocalPass.REFUSED
                }

                mine && provedAttachment(scope, ref) -> {
                    metrics.onSpoolAttachmentProved()
                    settleProved(scope, ref.aHash)
                    log("${SpoolUrl.host(url)}: attachment ${ref.aHash.take(LOG_HASH_CHARS)}… in ${scope.label}: proved, not uploaded")
                    LocalPass.PROVED
                }

                mine -> {
                    heldOrLocked(conn, scope, ref) ?: sizedOrDeferred(conn, scope, ref, blobStore)
                }

                else -> {
                    null
                }
            }

        /**
         * [passLocally]'s gates for a connection that takes none of this phone's uploads: held for its proof round, else
         * locked. Null when uploads are open, or opened since the caller looked, so the open connection's gates run.
         */
        private suspend fun heldOrLocked(
            conn: SpoolConnection,
            scope: Scope,
            ref: ScopeAttachments.Ref,
        ): LocalPass? =
            when {
                uploadsOn(conn) == SpoolUploads.Open -> {
                    null
                }

                holdsForProof(scope, ref) -> {
                    metrics.onSpoolAttachmentDeferred()
                    LocalPass.DEFERRED
                }

                settleLocked(conn, scope, ref.aHash) -> {
                    LocalPass.LOCKED
                }

                else -> {
                    null
                }
            }

        /** [passLocally]'s gates for an upload [conn] would take: too large for its ticket, or deferred (§9.5). */
        private suspend fun sizedOrDeferred(
            conn: SpoolConnection,
            scope: Scope,
            ref: ScopeAttachments.Ref,
            blobStore: ScopeBlobs,
        ): LocalPass? =
            when {
                tooLargeFor(conn, ref.aHash, blobStore) -> {
                    settleTooLarge(conn, scope, ref.aHash)
                    LocalPass.TOO_LARGE
                }

                deferAttachment(scope, ref) -> {
                    metrics.onSpoolAttachmentDeferred()
                    LocalPass.DEFERRED
                }

                else -> {
                    null
                }
            }

        /**
         * The attachments a round need not ask about: settled against this connection and, unless this is a
         * timed round finding the entry older than ATTACHMENT_RECHECK_MS, not due a second look. The spool
         * may evict what it held, and nothing on the wire says so — the recheck is how that is noticed.
         */
        private fun settledAttachmentsFor(
            scope: Scope,
            recheckOlder: Boolean,
        ): Set<String> =
            synchronized(settledAttachments) {
                val set = settledAttachments[scope.idHex] ?: return emptySet()
                if (recheckOlder) {
                    val horizon = clock() - ATTACHMENT_RECHECK_MS
                    set.values.removeAll { it <= horizon }
                }
                set.keys.toSet()
            }

        private fun settleAttachment(
            scope: Scope,
            aHash: String,
        ) {
            synchronized(settledAttachments) {
                val set = settledAttachments.getOrPut(scope.idHex) { LinkedHashMap() }
                set[aHash] = clock()
                while (set.size > BLOB_SET_MAX) set.remove(set.keys.first())
            }
        }

        /**
         * The attachments of [scope] already settled as proved on this connection ([provedUploads]), dropping the ones
         * no frame in [refs] names any more: once custody has aged a frame out, the hash it named is no candidate, and
         * keeping it would only grow the set over a long connection.
         */
        private fun provedFor(
            scope: Scope,
            refs: List<ScopeAttachments.Ref>,
        ): Set<String> =
            synchronized(settledAttachments) {
                val set = provedUploads[scope.idHex] ?: return emptySet()
                val named = refs.mapTo(HashSet()) { it.aHash }
                set.retainAll(named)
                set.toSet()
            }

        /** Settles [aHash] as proved held by its DM recipient ([LocalPass.PROVED]): out of every round on this connection. */
        private fun settleProved(
            scope: Scope,
            aHash: String,
        ) {
            synchronized(settledAttachments) {
                val set = provedUploads.getOrPut(scope.idHex) { LinkedHashSet() }
                set += aHash
                if (set.size > BLOB_SET_MAX) set.remove(set.first())
            }
        }

        /**
         * Settles [aHash] after its round trip, or says it is still owed: [done], or ours and refused by the files gate
         * on the way up — settled as locked until a files ticket reopens uploads here.
         */
        private fun settledAfter(
            conn: SpoolConnection,
            scope: Scope,
            aHash: String,
            mine: Boolean,
            done: Boolean,
        ): Boolean =
            when {
                done -> {
                    settleAttachment(scope, aHash)
                    true
                }

                mine && uploadsOn(conn) != SpoolUploads.Open && settleLocked(conn, scope, aHash) -> {
                    true
                }

                else -> {
                    false
                }
            }

        /**
         * Settles [aHash] as an upload [conn] would not take ([LocalPass.LOCKED]), for [reopenUploads] to undo; false,
         * settling nothing, when uploads opened since the caller looked. A ticket's answer lands on the reader while a
         * round runs: [reopenUploads] moves the state before it takes this lock, so the re-read here either sees it open
         * or settles first and is un-settled by it — never a locked entry left behind after the reopen ran.
         */
        private fun settleLocked(
            conn: SpoolConnection,
            scope: Scope,
            aHash: String,
        ): Boolean {
            val uploads =
                synchronized(settledAttachments) {
                    val uploads = uploadsOn(conn)
                    if (uploads == SpoolUploads.Open) return false
                    settleAttachment(scope, aHash)
                    val set = lockedUploads.getOrPut(scope.idHex) { LinkedHashSet() }
                    set += aHash
                    if (set.size > BLOB_SET_MAX) set.remove(set.first())
                    uploads
                }
            metrics.onSpoolAttachmentLocked()
            // An upload waits for a files ticket this phone may be able to fetch (C-7.6-27): no ticket, or one that has
            // lapsed. `pending` is one on its way, `flags` one no fetch would change, and a spent day stays spent.
            val reason = (uploads as? SpoolUploads.Locked)?.reason
            if (reason == SpoolUploads.MISSING || reason == SpoolUploads.EXPIRED) onUploadWanted(url)
            return true
        }

        /**
         * Whether [aHash], ours, is too large to go up on [conn] (C-7.6-32): the spool refused it `size` here, or its
         * `total = ⌈|A| / aChunkBytes⌉` is over [SpoolConnection.uploadLimitChunks]. False with no limit, and for a blob
         * no longer held, which the push itself settles.
         */
        private suspend fun tooLargeFor(
            conn: SpoolConnection,
            aHash: String,
            blobStore: ScopeBlobs,
        ): Boolean {
            if (synchronized(settledAttachments) { aHash in sizeRefused }) return true
            val limit = conn.uploadLimitChunks() ?: return false
            val size = blobStore.size(aHash) ?: return false
            return ScopeAttachments.chunkCount(size) > limit
        }

        /** Settles [aHash] as too large for [conn] ([LocalPass.TOO_LARGE]), for [reopenUploads] to undo. */
        private fun settleTooLarge(
            conn: SpoolConnection,
            scope: Scope,
            aHash: String,
        ) {
            synchronized(settledAttachments) {
                settleAttachment(scope, aHash)
                val set = tooLargeUploads.getOrPut(scope.idHex) { LinkedHashSet() }
                set += aHash
                if (set.size > BLOB_SET_MAX) set.remove(set.first())
            }
            log("${SpoolUrl.host(url)}: an attachment is over this ticket's limit (${conn.uploadLimitChunks()} chunks); not uploaded")
        }

        private fun scheduleAttachmentRetry(scope: Scope) {
            val host = this@ScopeSync.session ?: return
            attachmentRetries.compute(scope.idHex) { _, existing ->
                if (existing?.isActive == true) {
                    existing
                } else {
                    host.launch {
                        delay(attachmentRetryMs)
                        markDirty(scope.idHex)
                    }
                }
            }
        }

        /** Pulls the chunks we still lack and, once whole, verifies and stores the attachment. */
        @Suppress("LongParameterList") // the §9.5 step's inputs; a parameter object would only relocate them
        private suspend fun fetchAttachment(
            conn: SpoolConnection,
            scope: Scope,
            ref: ScopeAttachments.Ref,
            aid: ByteArray,
            presence: SpoolReply.Presence,
            blobStore: ScopeBlobs,
        ): Boolean {
            // Dead is final; no chunks yet is not — the peer may push them any moment, so that is pending.
            if (presence.dead) return true
            if (presence.total <= 0) return false
            val key = "${scope.idHex}|${ref.aHash}"
            val assembly = assemblyFor(scope, key, ref, presence) ?: return false
            if (!pullChunks(conn, scope, ref, aid, presence, assembly, key)) return false
            if (!assembly.isComplete()) return false
            assemblies.remove(key)
            // The decisive check: the bytes must hash to the address the frame named.
            val bytes = assembly.finish()
            if (bytes == null) {
                quarantineAttachment(scope, ref.aHash)
                return true
            }
            blobStore.save(ref.aHash, ref.mime ?: FALLBACK_MIME, bytes)
            metrics.onSpoolAttachmentPulled()
            onAttachmentObtained(ref.aHash)
            return true
        }

        /**
         * The in-flight buffer for one attachment: the existing one when it still agrees with the spool's
         * chunk count, else a fresh one. Null when the concurrency cap is reached (try again next round)
         * or the declared `total` is out of range — a member lying inside the AEAD, so quarantine.
         */
        private fun assemblyFor(
            scope: Scope,
            key: String,
            ref: ScopeAttachments.Ref,
            presence: SpoolReply.Presence,
        ): ScopeAttachments.Assembly? {
            assemblies[key]?.let { held -> if (held.total == presence.total) return held }
            if (assemblies.size >= MAX_ASSEMBLIES && !assemblies.containsKey(key)) return null
            val fresh = runCatching { ScopeAttachments.Assembly(ref.aHash, presence.total) }.getOrNull()
            if (fresh == null) quarantineAttachment(scope, ref.aHash) else assemblies[key] = fresh
            return fresh
        }

        /** Fetches the windows we still need. False means stop — a dead socket or an unusable chunk. */
        @Suppress("LongParameterList") // one hop below fetchAttachment; the same inputs, threaded once
        private suspend fun pullChunks(
            conn: SpoolConnection,
            scope: Scope,
            ref: ScopeAttachments.Ref,
            aid: ByteArray,
            presence: SpoolReply.Presence,
            assembly: ScopeAttachments.Assembly,
            key: String,
        ): Boolean {
            val maxAget = (conn.limits?.maxAget ?: DEFAULT_MAX_AGET).coerceAtLeast(1)
            val wanted = (0 until presence.total).filter { it !in assembly.held && ScopeAttachments.bitSet(presence.bits, it) }
            for (window in ScopeAttachments.windows(wanted, maxAget)) {
                val outcome = conn.aget(scope.id, aid, window.first, window.last - window.first + 1) ?: return false
                // A chunk outside the window we named, or over the structural chunk size, never reaches
                // `absorb` — so quarantine the aid here instead, exactly as `absorb` would (C-9.5-4).
                if (outcome.rejected) {
                    quarantineAttachment(scope, ref.aHash)
                    assemblies.remove(key)
                    return false
                }
                val chunks = outcome.chunks
                if (chunks.isEmpty()) return false // nothing served; the next round re-reads the bitmap
                for (chunk in chunks) {
                    if (!absorb(scope, ref, assembly, presence.total, chunk)) {
                        assemblies.remove(key)
                        return false
                    }
                }
            }
            return true
        }

        /** Opens one chunk and files it, or reports the failure that quarantines the whole attachment. */
        private fun absorb(
            scope: Scope,
            ref: ScopeAttachments.Ref,
            assembly: ScopeAttachments.Assembly,
            total: Int,
            chunk: SpoolAchunk,
        ): Boolean {
            val opened = runCatching { ScopeCrypto.openChunk(scope.keys, scope.id, chunk.data) }.getOrNull()
            if (opened == null || !inPosition(opened, ref, total, chunk)) {
                quarantineAttachment(scope, ref.aHash)
                return false
            }
            // `put` also refuses a duplicate, which is not a fault — only a genuinely bad chunk is.
            return assembly.put(opened.index, opened.data) || opened.index in assembly.held
        }

        /**
         * Whether a chunk's sealed header says what we asked for. The header is inside the AEAD, so this
         * catches a *member* replaying a chunk out of position — the only party able to produce one.
         */
        private fun inPosition(
            opened: ScopeCrypto.AttachChunk,
            ref: ScopeAttachments.Ref,
            total: Int,
            chunk: SpoolAchunk,
        ): Boolean = hex(opened.aHash) == ref.aHash && opened.total == total && opened.index == chunk.idx

        /** Uploads the chunks this spool's bitmap says it lacks, inside the scope's liveness window. */
        @Suppress("LongParameterList") // mirrors fetchAttachment
        private suspend fun pushAttachment(
            conn: SpoolConnection,
            scope: Scope,
            ref: ScopeAttachments.Ref,
            aid: ByteArray,
            aHashBytes: ByteArray,
            presence: SpoolReply.Presence,
            blobStore: ScopeBlobs,
        ): Boolean {
            // Every early return here is a reason no later round would act differently — settled, not pending.
            if (!worthPushing(scope, ref, presence)) return true
            // An attachment this relay took whole, or refused for good, within the hour is not put again yet.
            val aidHex = hex(aid)
            if (sentAttachments.holds(aidHex)) return true
            if (rateBackoff.waiting(aidHex)) return false
            val bytes = blobStore.bytes(ref.aHash) ?: return true
            if (bytes.isEmpty() || bytes.size > ScopeAttachments.MAX_ATTACHMENT_BYTES) return true
            val total = ScopeAttachments.chunkCount(bytes.size)
            // A spool holding a different chunk count for this id is serving another member's
            // disagreement; first write wins there, so adding ours would only collect `conflict`s.
            if (presence.total != 0 && presence.total != total) return true
            // C-7.6-32, again here: a ticket accepted since [passLocally] looked may carry an `am` this is over.
            if (conn.uploadLimitChunks()?.let { total > it } == true) {
                settleTooLarge(conn, scope, ref.aHash)
                return true
            }
            return putMissingChunks(conn, scope, ref, aid, aHashBytes, bytes, total, presence)
        }

        /** [pushAttachment]'s upload: the chunks [presence] says this spool lacks, and what the run comes to. */
        private suspend fun putMissingChunks(
            conn: SpoolConnection,
            scope: Scope,
            ref: ScopeAttachments.Ref,
            aid: ByteArray,
            aHashBytes: ByteArray,
            bytes: ByteArray,
            total: Int,
            presence: SpoolReply.Presence,
        ): Boolean {
            val aidHex = hex(aid)
            // Held back for want of a stamp, or parked: mining again before that ends would only spend the budget again. After it
            // the next put mines again, unless a full search for that scope, day and bits came up empty ([ExhaustedSearches]).
            if (pushesHeldUntil(scope.idHex) > clock()) return false
            val stamp = stampFor(scope, conn.powBits)
            if (stamp == null && demands.live(scope.idHex)) {
                heldBack(scope)
                return false
            }
            val lacking = (0 until total).filter { presence.total == 0 || !ScopeAttachments.bitSet(presence.bits, it) }
            // A chunk the relay took twice this hour isn't put again, whatever its `ahave` says.
            val missing = lacking.filterNot { sentChunks.spent(aidHex, it) }
            if (missing.isEmpty() && lacking.isNotEmpty()) return true
            val run = putChunks(conn, scope, ref, aid, aHashBytes, bytes, total, missing, stamp)
            // The spool's own `size` (S-7.6-31): too large for this relay, whatever we computed. Settled, never a lock, and
            // nothing marked spent (C-7.6-32).
            if (run.end == ChunkPut.TOO_LARGE) {
                refusedSize(conn, scope, ref.aHash)
                return true
            }
            // Its scope left the table before any chunk went: nothing reached the relay, so nothing is remembered as sent, and
            // the scope, back in a table, is put to again at once.
            if (run.end == ChunkPut.WITHHELD && run.sent == 0) return false
            noteRun(scope, aidHex, run, missing.size)
            if (run.end != null) return false
            logUploaded(scope, ref, missing.size, total)
            countAttachment(scope, ref, aid, listed = missing.isEmpty(), whole = run.stored == missing.size)
            return true
        }

        /** What a run of [missing] chunks of [aidHex] comes to in the memo and the back-off. */
        private fun noteRun(
            scope: Scope,
            aidHex: String,
            run: ChunkRun,
            missing: Int,
        ) {
            // A run that put chunks counts as sent whatever ended it, but for a gate that asks us back or a `rate`.
            val counted = run.sent > 0 && run.end != ChunkPut.GATED && run.end != ChunkPut.RATED
            // A stamp demand or a refused stamp, as a push's;
            // and a lock a ticket of other bytes may lift on this connection.
            val demand =
                when {
                    !counted -> StampDemand.NONE
                    run.end == ChunkPut.ASKED || run.end == ChunkPut.LOCKED -> StampDemand.FIRST
                    run.end == ChunkPut.STALE -> StampDemand.STALE
                    else -> StampDemand.NONE
                }
            noteSent(sentAttachments, aidHex, scope, counted, demand)
            if (run.end == null && run.stored == missing) rateBackoff.stored(aidHex)
        }

        /** Puts each of [missing], sealed, until one ends the run ([ChunkPut.STOP], [ChunkPut.RATED], [ChunkPut.TOO_LARGE]). */
        @Suppress("LongParameterList") // the run's inputs, threaded once from the attachment pass
        private suspend fun putChunks(
            conn: SpoolConnection,
            scope: Scope,
            ref: ScopeAttachments.Ref,
            aid: ByteArray,
            aHashBytes: ByteArray,
            bytes: ByteArray,
            total: Int,
            missing: List<Int>,
            stamp: PowStamp?,
        ): ChunkRun {
            var stored = 0
            for ((sent, index) in missing.withIndex()) {
                val sealed =
                    ScopeCrypto.sealChunk(scope.keys, scope.id, aHashBytes, index, total, ScopeAttachments.sliceAt(bytes, index))
                when (val put = putOrRetry(conn, scope, aid, index, total, sealed, stamp)) {
                    ChunkPut.STORED -> {
                        // The scope's place is spent at its first stored chunk (the session-set contract §11, revision 157):
                        // a run something ends partway has spent it too, so the next scope doesn't start free. Its later
                        // chunks, and a resumed run here, find the aid counted and spend nothing more.
                        if (stored++ == 0) counts.attachmentTaken(scope, ref, hex(aid), listed = false)
                        sentChunks.stored(hex(aid), index)
                    }

                    ChunkPut.NEXT -> {
                        // Not stored and not the end of the run: the next chunk goes.
                    }

                    // Withheld went nowhere: the run counts only the chunks before it, which did.
                    ChunkPut.WITHHELD -> {
                        return ChunkRun(sent, stored, put)
                    }

                    else -> {
                        return ChunkRun(sent + 1, stored, put)
                    }
                }
            }
            return ChunkRun(missing.size, stored, null)
        }

        /** The spool's own `size` for [aHash] (S-7.6-31): too large for this relay, whatever we computed. Settled, never a lock. */
        private fun refusedSize(
            conn: SpoolConnection,
            scope: Scope,
            aHash: String,
        ) {
            synchronized(settledAttachments) {
                sizeRefused += aHash
                if (sizeRefused.size > BLOB_SET_MAX) sizeRefused.remove(sizeRefused.first())
            }
            settleTooLarge(conn, scope, aHash)
        }

        /**
         * The spool holds every chunk of [ref] in [scope] now: by our puts, or [listed] already. The copy count spends the
         * scope's place ([SpoolCopies.onPushed] / [SpoolCopies.onListed]); an attachment spends no pushes.
         */
        private fun countAttachment(
            scope: Scope,
            ref: ScopeAttachments.Ref,
            aid: ByteArray,
            listed: Boolean,
            // Every put answered `ok`: a refused chunk leaves the scope short, and spends no place.
            whole: Boolean,
        ) {
            if (whole) counts.attachmentTaken(scope, ref, hex(aid), listed)
        }

        // One line per attachment of ours that went up, by hash: the counters count chunks, and say nothing of which one.
        private fun logUploaded(
            scope: Scope,
            ref: ScopeAttachments.Ref,
            chunks: Int,
            total: Int,
        ) {
            if (chunks == 0) return
            log("${SpoolUrl.host(url)}: attachment ${ref.aHash.take(LOG_HASH_CHARS)}… in ${scope.label}: uploaded $chunks/$total chunks")
        }

        /** A retiring scope is drained, a dead attachment is gone, and §9.2 bars an aged-out frame's bytes. */
        private fun worthPushing(
            scope: Scope,
            ref: ScopeAttachments.Ref,
            presence: SpoolReply.Presence,
        ): Boolean = !scope.retiring && !presence.dead && ref.sentAt + boundsFor(scope).ttlMs > clock()

        /** [putChunk], and once more after a `rate` (S-6.4-4): a second `rate` ([ChunkPut.RATED] again) ends this attachment. */
        private suspend fun putOrRetry(
            conn: SpoolConnection,
            scope: Scope,
            aid: ByteArray,
            index: Int,
            total: Int,
            sealed: ByteArray,
            stamp: PowStamp?,
        ): ChunkPut =
            putChunk(conn, scope, aid, index, total, sealed, stamp)
                .let {
                    if (it == ChunkPut.RATED &&
                        !rateBackoff.waiting(hex(aid))
                    ) {
                        putChunk(conn, scope, aid, index, total, sealed, stamp)
                    } else {
                        it
                    }
                }

        /**
         * Stores one sealed chunk: [ChunkPut.STORED] on an `ok`, [ChunkPut.NEXT] when it was refused but the next one is
         * worth trying, [ChunkPut.RATED] after a `rate` whose hint was waited out, [ChunkPut.STOP] when the rest of this
         * attachment is not, or [ChunkPut.TOO_LARGE] when the spool refused it `size` (S-7.6-31).
         */
        @Suppress("LongParameterList") // the aput record's own field list
        private suspend fun putChunk(
            conn: SpoolConnection,
            scope: Scope,
            aid: ByteArray,
            index: Int,
            total: Int,
            sealed: ByteArray,
            stamp: PowStamp?,
        ): ChunkPut {
            val underMark = demands.marked(scope.idHex)
            val underTicket = acceptedTicket
            // As [pushOne]'s: the table at the send itself. A withheld chunk ends the attachment here, counted nowhere.
            val reply = conn.aput(scope.id, aid, index, total, ScopeCrypto.blobId(sealed), sealed, stamp) { inTable(scope) }
            if (reply is SpoolReply.Withheld) return ChunkPut.WITHHELD
            if (reply is SpoolReply.Ok) {
                metrics.onSpoolAttachmentPushed()
                return ChunkPut.STORED
            }
            if (reply !is SpoolReply.Failed) return ChunkPut.STOP
            // The files gate (S-7.6-22), ahead of [survivable], which frame PUSH shares: no strike, no error to show —
            // the connection's upload state says it — and no further chunk on this connection until it reopens. `size`
            // is the one word that is about this attachment alone (C-7.6-32).
            if (reply.code == SpoolErrCode.TICKET) {
                if (reply.msg == SpoolUploads.SIZE) return ChunkPut.TOO_LARGE
                uploadRefused(conn, reply.msg, underTicket)
                return ChunkPut.LOCKED
            }
            // A second stamp demand within the hour parks and counts; the put the first answered counts too.
            val demand = demands.of(scope.idHex, reply, underMark, stamp != null)
            if (demand != StampDemand.REPEAT && stampDemand(scope.idHex, reply, stamp)) return ChunkPut.ASKED
            refused(reply.code)
            val end = refusedChunk(conn, scope, hex(aid), reply, demand)
            // A refused stamp parks the scope as a push's does, and the chunk counts and goes again after the park.
            return if (demand == StampDemand.STALE) ChunkPut.STALE else end
        }

        /** What a refused `aput` does next, by its kind; `ticket` was handled before. */
        private suspend fun refusedChunk(
            conn: SpoolConnection,
            scope: Scope,
            aidHex: String,
            reply: SpoolReply.Failed,
            demand: StampDemand,
        ): ChunkPut =
            when (byScope(answerOf(reply, aput = true), demand, scope.idHex in resubbed)) {
                PushAnswer.RATE -> {
                    rateBackoff.rated(aidHex, reply.retryMs)
                    survivable(scope, reply)
                    ChunkPut.RATED
                }

                PushAnswer.BLOB -> {
                    ChunkPut.NEXT
                }

                PushAnswer.RESUB -> {
                    resubscribe(conn, scope)
                    ChunkPut.GATED
                }

                PushAnswer.COME_BACK -> {
                    survivable(scope, reply)
                    ChunkPut.GATED
                }

                else -> {
                    parkAndFree(scope)
                    ChunkPut.STOP
                }
            }

        private fun quarantineAttachment(
            scope: Scope,
            aHash: String,
        ) {
            val now = clock()
            val fresh =
                synchronized(invalidAttachments) {
                    val set = invalidAttachments.getOrPut(scope.idHex) { LinkedHashMap() }
                    // Remove-then-put so a re-quarantine moves to the young end and restarts its clock.
                    val previous = set.remove(aHash)
                    while (set.size >= BLOB_SET_MAX) set.remove(set.keys.first())
                    set[aHash] = now
                    previous == null || previous + boundsFor(scope).ttlMs <= now
                }
            if (fresh) metrics.onSpoolInvalid()
        }

        /**
         * The attachments still quarantined for [scope], dropping the ones whose horizon has passed. The
         * horizon is the scope TTL: a spool stamps an attachment's life at its first chunk on that clock
         * (S-6.5-4) and a bad chunk is permanent for that copy's life (S-6.5-7), so by `quarantinedAt +
         * ttlMs` the poisoned copy is gone and a re-upload — if a member ever makes one — is a fresh object.
         */
        private fun quarantinedAttachments(scope: Scope): Set<String> {
            val horizon = clock() - boundsFor(scope).ttlMs
            return synchronized(invalidAttachments) {
                val set = invalidAttachments[scope.idHex] ?: return emptySet()
                set.values.removeAll { it <= horizon }
                set.keys.toSet()
            }
        }

        private fun handleDigest(digest: SpoolDigest) {
            val scopeHex = hex(digest.scope)
            // Anchors are keyed by scope with no other bound, so a spool naming scopes we do not carry
            // would grow these maps without limit. We only ever asked about our own.
            val scope = scopes.firstOrNull { it.idHex == scopeHex } ?: return
            if (answeredAsNoCommons(scope, digest)) {
                markStale(scope)
                return
            }
            if (scope.commonsId != null) clearStale(scope)
            // A digest is the spool holding the scope, so it asks no stamp for it again until it sheds it; but a demand on a
            // push or an `aput` stands its hour. A shed starts no search: its next pushes carry a stamp already held.
            val digested = demands.onDigest(scopeHex, digest.count, first = scopeHex !in digestSeen)
            if (digested.shed) shedHere += scopeHex else shedHere -= scopeHex
            if (!digested.marked) stampDemanded.remove(scopeHex)
            // The scope's first digest on this connection, or an empty one, may mean it was shed.
            if (digestSeen.add(scopeHex) || digest.count == 0) {
                sentFrames.forget(scopeHex)
                sentAttachments.forget(scopeHex)
            }
            val value = ScopeCrypto.digestValue(digest.digest)
            val moved = spoolDigests.put(scopeHex, value) != value
            val grew = spoolCounts.put(scopeHex, digest.count) != digest.count
            // A commons SUB is answered with the bounds the spool pinned, not the ones we declared (§7.4) —
            // clamped like the HELLO's copy, since what is pinned here sizes what we track for the room.
            if (scope.commonsId != null) pinnedBounds[scopeHex] = digest.bounds.clamped()
            // Only a digest that says something new is a reason to heal: the unsolicited fan-out repeats the
            // anchor we already hold. An absent anchor (the SUB's answer on a fresh session) always is.
            if (moved || grew) markDirty(scopeHex)
        }

        /**
         * Live fan-out (§7.2). Unsolicited by design, so the correlation gate that bounds `pull` cannot
         * reach it and size is the only bound left: a frame over the `maxBlob` we declared for this scope
         * can never be one we would hold. An event that then fails validation is released and dropped,
         * never quarantined ([Source.EVENT]) — §9.3 is written for a *pulled* blob, and an id we never
         * pulled cannot drive the re-pull loop the invalid set exists to stop. If the spool really holds
         * it, the next listing names it and the pull path quarantines it properly — and the digest that
         * counts it is what brings that listing, so a round's re-anchor never writes over one ([reanchor]).
         */
        private suspend fun handleEvent(event: SpoolEvent) {
            val scope = mine(scopes, connection).firstOrNull { it.idHex == hex(event.scope) } ?: return
            if (event.data.size > boundsFor(scope).maxBlob) return
            if (accept(scope, event.blobId, event.data, Source.EVENT) == Accept.DELIVERED) markDirty(scope.idHex)
            flushAccounted()
        }

        /**
         * A cast another member sent (docs/VOICE_CALLS.md §2.7): opened, held to the cast set, authenticated by
         * [canCarry] exactly as a pulled blob is (pinned key, signature), then handed to [deliver] as a frame for this
         * phone alone — `ttl = 0`, so no neighbour is flooded with it. That is the whole path: a cast is never claimed,
         * accounted, quarantined, folded or counted as presence, and a failure is dropped and forgotten. It is never
         * listed, so nothing can drive a re-pull, and a spool that never advertised casts has its casts ignored.
         */
        private suspend fun handleCast(cast: SpoolCast) {
            val conn = connection ?: return
            val maxBytes = conn.cast?.maxBytes ?: return
            if (cast.data.size > maxBytes) return
            val scope = mine(scopes, conn).firstOrNull { it.idHex == hex(cast.scope) } ?: return
            val opened = ScopeFrames.openCast(scope, selfId(), cast.data, groupCasts) ?: return
            // A group call's chunk nobody here could open never costs a signature check (ADR 2026-12.f92p).
            val group = scope.groupId
            if (group != null && opened.env.type == FrameType.GROUP_TALK && !groupTalkWanted(group, opened.env.senderId)) return
            if (!canCarry(opened.wire, opened.env)) return
            val _ = deliver(opened.wire, opened.env, SPOOL_SOURCE_PREFIX + url)
        }

        /**
         * A sig another member sent (§7.8): [handleCast]'s path under the signal set (C-7.8-13, C-7.8-14). Opened, held to
         * the set, authenticated by [canCarry], then handed to [deliver] as a frame for this phone alone (`ttl = 0`). It is
         * never claimed, accounted, quarantined, folded or counted as presence, and one that fails is dropped and
         * forgotten; the router marks nothing seen for a frame it then refuses. A spool that never advertised sigs has its
         * sigs ignored.
         */
        private suspend fun handleSig(sig: SpoolSig) {
            val conn = connection ?: return
            val maxBytes = conn.sig?.maxBytes ?: return
            if (sig.data.size > maxBytes) return
            val scope = mine(scopes, conn).firstOrNull { it.idHex == hex(sig.scope) } ?: return
            val opened = ScopeFrames.openSig(scope, selfId(), sig.data) ?: return
            if (!canCarry(opened.wire, opened.env)) return
            val _ = deliver(opened.wire, opened.env, SPOOL_SOURCE_PREFIX + url)
        }

        private fun handleScopeError(
            scopeHex: String?,
            code: String,
            retryMs: Long?,
        ) {
            // A creation gate is never asked for a commons (S-7.4-3): one asked for ours means the room is gone.
            val commons = scopeHex?.let { hex -> scopes.firstOrNull { it.idHex == hex && it.commonsId != null } }
            if (commons != null && (code == SpoolErrCode.POW || code == SpoolErrCode.QUOTA)) {
                markStale(commons)
                return
            }
            val stamped = scopeHex != null && scopeHex in stampedSubs
            if (scopeHex != null && code == SpoolErrCode.POW && demanded(scopeHex, stamped, scopeHex in subSentUnderDemand)) return
            refused(code)
            when (code) {
                SpoolErrCode.RATE -> rateHeld(scopeHex, retryMs)
                SpoolErrCode.QUOTA, SpoolErrCode.POW -> scopeHex?.let { parkRefused(it, code, retryMs, stamped) }
                else -> Unit
            }
        }

        /**
         * A whole `sub` record refused: a `rate` halves the pacer's estimate (its scopes are already held), and a code this
         * client doesn't know parks them at the park's floor. `quota` and `pow` were parked scope by scope already.
         */
        private fun subRecordRefused(
            code: String,
            refused: List<String>,
        ) {
            when (code) {
                SpoolErrCode.RATE -> subPacer.onRate(record = true)
                SpoolErrCode.QUOTA, SpoolErrCode.POW -> Unit
                else -> refused.forEach { park(it, null) }
            }
        }

        /** A `rate`: it drains the pacer's estimate, and one entry's ([scopeHex]) is held for the spool's hint (revision 125). */
        private fun rateHeld(
            scopeHex: String?,
            retryMs: Long?,
        ) {
            subPacer.onRate(record = false)
            if (scopeHex == null) return
            val hold = (retryMs ?: SubPacer.RATE_HOLD_MIN_MS).coerceIn(SubPacer.RATE_HOLD_MIN_MS, SubPacer.RATE_HOLD_MAX_MS)
            rateHeldUntil[scopeHex] = pace() + hold
            scheduleSubPass(hold)
        }

        /**
         * A `quota` or `pow` for [scopeHex]: parked, not retried every tick (C-9.1-5). A refused stamp is stale (day rollover,
         * or the spool raised its difficulty), so it is dropped; the next ask is answered from the day's found stamp unless the
         * relay raised its bits or the day changed, when it searches. A `pow` on a SUB that went [stamped] = false says
         * nothing of the stamp held, which stays.
         */
        private fun parkRefused(
            scopeHex: String,
            code: String,
            retryMs: Long?,
            stamped: Boolean,
        ) {
            if (code == SpoolErrCode.POW && stamped) stamps.remove(scopeHex)
            park(scopeHex, retryMs)
        }

        /** Parks [scopeHex] after a `quota` or `pow` (C-9.1-5): no `sub` and no push into it until the park ends. */
        private fun park(
            scopeHex: String,
            retryMs: Long?,
        ) {
            refusedUntil[scopeHex] = clock() + (retryMs ?: MIN_REFUSAL_PARK_MS).coerceIn(MIN_REFUSAL_PARK_MS, MAX_REFUSAL_PARK_MS)
        }

        /**
         * §4.4 validation, then the mesh carry gate, then §9.4's bridge. A failure on the pull path
         * quarantines the id; on the event path it is merely released (see [refuse]).
         *
         * A blob arrives twice whenever a live `event` races the heal round that was already pulling it —
         * routine, since the pull set is computed before the events land. Re-delivering is *harmless*
         * (the router's SeenSet dedups), but it would re-run the AEAD and inflate the bridged count that
         * Diagnostics presents as "messages received via relays", so an accepted id is remembered for the
         * life of the connection. The memory is per (spool, scope) and dropped on reconnect, so a custody
         * wipe still re-converges by the ordinary route.
         *
         * The claim is taken *before* validation on purpose: the two racers run on different coroutines
         * (the pump and the worker), so claiming after would re-open double delivery. What makes the
         * early claim safe is that it is held only by a delivery — every other outcome releases it — and
         * that claiming never evicts: garbage therefore costs the guard nothing, however much of it a
         * spool sends.
         */
        private suspend fun accept(
            scope: Scope,
            blobId: ByteArray,
            data: ByteArray,
            source: Source,
            // The end-of-round second look at a parked post: it does not count against the park budget.
            retry: Boolean = false,
        ): Accept {
            val idHex = hex(blobId)
            if (!claim(scope.idHex, idHex)) return Accept.SKIPPED
            val outcome = acceptClaimed(scope, idHex, blobId, data, source, retry)
            if (outcome == Accept.DELIVERED) settle(scope.idHex) else release(scope.idHex, idHex)
            return outcome
        }

        @Suppress("LongParameterList") // the accept step's inputs, threaded once past the claim
        private suspend fun acceptClaimed(
            scope: Scope,
            idHex: String,
            blobId: ByteArray,
            data: ByteArray,
            source: Source,
            retry: Boolean,
        ): Accept {
            val opened = ScopeFrames.open(scope, selfId(), blobId, data) ?: return refuse(scope, idHex, source)
            if (scope.commonsId != null && opened.env.type == FrameType.COMMONS) {
                // The park budget is spent by pulls only: an event flood must not be able to burn it.
                val countPark = !retry && source == Source.PULL
                return acceptCommonsPost(scope, scope.commonsId, idHex, blobId, opened, source, countPark)
            }
            if (!canCarry(opened.wire, opened.env)) return refuse(scope, idHex, source)
            metrics.onSpoolPulled()
            // Stamped BEFORE delivery, still never a gate (ADR 2026-09.y5f3): the receipt answering the DM
            // that reveals this peer is originated inside [deliver], and the LoRa plane's Internet cover
            // has to already know the peer is here for that receipt to stay off the air.
            notePeerPresence(scope, opened.env, idHex, source)
            val generation = rootGeneration(opened.env.senderId)
            val bridged = deliver(opened.wire, opened.env, SPOOL_SOURCE_PREFIX + url)
            val admitted = bridged == Bridged.ADMITTED
            metrics.onSpoolBridged()
            if (scope.commonsId != null) {
                // A member's profile (the only other frame a commons carries). Custody keeps it — it is a
                // profile — so the store-asks rule below would never account it, and our own push set holds
                // only our own; without this the room's digest could never match ours.
                onCommonsMember(scope.commonsId, opened.env.senderId)
                if (account(scope.idHex, idHex, blobId)) metrics.onSpoolAccounted()
                return Accept.DELIVERED
            }
            // §9.6. Delivery is done and it was worth doing — but if custody did not keep the frame, no
            // future round can ever fold this blob into `local`, so re-pulling it can only repeat this
            // work. Asking the store rather than re-deriving the rule is deliberate: "will custody hold
            // it" is the store's own dead-on-arrival + quota decision (`ForwardRepository.store`), and a
            // second copy of a convergence-critical TTL rule here is exactly how the two drift apart.
            return settleBridged(scope, idHex, blobId, opened, admitted, generation, untested = bridged == Bridged.UNTESTED)
        }

        /**
         * [acceptClaimed]'s §9.6 step for a bridged DM, pair or group blob: remembered as custodied, accounted, or held back
         * for one later pull (C-9.6-5, and an [untested] copy).
         */
        @Suppress("LongParameterList") // the bridged copy and what its delivery said
        private suspend fun settleBridged(
            scope: Scope,
            idHex: String,
            blobId: ByteArray,
            opened: ScopeFrames.Opened,
            admitted: Boolean,
            // The sender's root generation read before the delivery ([rootGeneration]).
            generation: Long,
            // The router took it as a duplicate and couldn't hand it to the sealed-again test ([Bridged.UNTESTED]).
            untested: Boolean = false,
        ): Accept {
            val until = if (admitted) persistUntil(scope, opened.env) else null
            // "Holds" is a live row (#366): an expired one the custody sweep has not reclaimed yet is in no fold, ours or the
            // spool's, so `has` would leave the blob neither held nor accounted. And holds *this blob*: custody keeps the first
            // bytes under an id (ADR 2026-10.dmgw), so a sender's re-seal of a DM whose original we custody seals to another
            // blob, which custody will never fold. Compared byte for byte, signature included (a signature names one signing,
            // and the blob seals both), never through a seal (C-9.6-1).
            val row = store.frame(opened.env.id, clock())
            if (admitted) synchronized(heldBack) { forgetHeld(scope.idHex, idHex) }
            val sameBlob = row != null && row.signed.contentEquals(opened.wire.signed) && row.sig.contentEquals(opened.wire.sig)
            // Held back only for the sender custody already holds under the id, when it holds one (C-9.6-5).
            val holdable = holdable(admitted, opened.env, row?.envelope?.senderId)
            // An untested copy the sealed-again test would take goes before the custody match: an exact copy of a held DM is
            // owed its test too (§4, revision 69's exact-copy answer), and remembered as custodied it would never come again.
            // The candidate read stands in for the match's other work, keeping a routine echo out of the held-back set.
            settleUntested(scope, idHex, blobId, opened.env, until, untested && holdable)?.let { return it }
            when {
                sameBlob -> {
                    rememberCustodied(scope.idHex, idHex, Custodied(opened.env.id, until))
                    roundDelivered.get()?.let { seen -> synchronized(seen) { seen.add(row) } }
                }

                holdable && holdBack(scope, idHex, opened.env) -> {
                    return Accept.DEFERRED
                }

                account(scope.idHex, idHex, blobId, until) -> {
                    metrics.onSpoolAccounted()
                    noteWaitingOpen(scope.idHex, idHex, opened.env, WaitingCopy(admitted, until, generation))
                }
            }
            // Settled without being held again: a held entry for it is done. Left, an exact copy's entry would stay due for good
            // and list its scope every round (a retry the router didn't admit but handed on: a reopen guard, a refusal, the id
            // re-marked in its window).
            synchronized(heldBack) { forgetHeld(scope.idHex, idHex) }
            return Accept.DELIVERED
        }

        /**
         * [settleBridged]'s step for an [untested] copy that may be held back: one the sealed-again test would take is held
         * back, or accounted if the set is full; null for any other, which settles as a duplicate always did.
         */
        @Suppress("LongParameterList") // the bridged copy and what its settle step already read
        private suspend fun settleUntested(
            scope: Scope,
            idHex: String,
            blobId: ByteArray,
            env: RelayEnvelope,
            until: Long?,
            untested: Boolean,
        ): Accept? {
            if (!untested || !sealedAgainCandidate(env)) return null
            if (holdBack(scope, idHex, env, untested = true)) return Accept.DEFERRED
            if (account(scope.idHex, idHex, blobId, until)) metrics.onSpoolAccounted()
            return Accept.DELIVERED
        }

        /**
         * Remembers an accounted copy whose frame may still open ([waitingOpen]): one the router admitted, kept off the ledger
         * (no expiry), whose own open just failed in a way `openLater` names curable — the pipeline clears that mark on a
         * failure it does not call curable, so the read is this delivery's. A copy already handed back once ([rePulled]) is
         * not: it stays accounted for good. One whose sender's root moved while it was delivered (the adoption it waits for
         * may have run before the failure was noted) is handed back at once, without spending that one re-pull: the move may
         * be another root change (our own re-root, a forget). Drops the oldest past the bound.
         */
        private fun noteWaitingOpen(
            scopeHex: String,
            idHex: String,
            env: RelayEnvelope,
            copy: WaitingCopy,
        ) {
            if (!copy.admitted || copy.until != null || !openLater(env.id)) return
            val moved = rootGeneration(env.senderId) != copy.generation
            val noted =
                synchronized(waitingOpen) {
                    // Not the copy's one re-pull, and ahead of it: the move may be no adoption at all (our own re-root, a
                    // forget), and a copy that spent its re-pull on an earlier move-free adoption still comes back once per move.
                    // Each move is a committed root change, so this hand-back is bounded by those.
                    if (moved) return@synchronized true
                    if (rePulled[scopeHex]?.contains(idHex) == true) return@synchronized false
                    val waiting = waitingOpen.getOrPut(scopeHex) { LinkedHashMap() }
                    waiting.remove(idHex)
                    waiting[idHex] = env.id to env.senderId
                    while (waiting.size > BLOB_SET_MAX) waiting.remove(waiting.keys.first())
                    true
                }
            if (noted && moved) handBack(scopeHex, idHex, env.id)
        }

        /** Records [idHex] as handed back once in [scopeHex] ([rePulled]); called under [waitingOpen]'s lock. */
        private fun markRePulled(
            scopeHex: String,
            idHex: String,
        ) {
            val once = rePulled.getOrPut(scopeHex) { LinkedHashSet() }
            once.add(idHex)
            while (once.size > BLOB_SET_MAX) once.remove(once.first())
        }

        /** Un-accounts [idHex] in [scopeHex], releases its claim and marks the scope, so the next connected round pulls it. */
        private fun handBack(
            scopeHex: String,
            idHex: String,
            envelopeId: String,
        ) {
            synchronized(accounted) { accounted[scopeHex]?.remove(idHex) }
            release(scopeHex, idHex)
            log("${SpoolUrl.host(url)}: pulling ${envelopeId.take(LOG_HASH_CHARS)} again: its frame may open now")
            markDirty(scopeHex)
        }

        /**
         * [ScopeSync.repullOpenable] on this relay: each of [senderId]'s waiting copies whose frame still waits is taken out
         * of [waitingOpen] and handed back once ([handBack], [rePulled]), so the next connected round pulls it again. Not
         * written to the ledger (an `openLater` copy never is), so nothing on disk moves. A copy that opened since stays
         * accounted.
         */
        fun repullOpenable(senderId: String) {
            val due =
                synchronized(waitingOpen) {
                    waitingOpen
                        .flatMap { (scopeHex, waiting) ->
                            waiting
                                .filterValues { (_, sender) -> sender == senderId }
                                .map { (idHex, entry) -> Triple(scopeHex, idHex, entry.first) }
                                .onEach { waiting.remove(it.second) }
                        }.filter { (scopeHex, idHex, envelopeId) ->
                            openLater(envelopeId).also { if (it) markRePulled(scopeHex, idHex) }
                        }
                }
            for ((scopeHex, idHex, envelopeId) in due) handBack(scopeHex, idHex, envelopeId)
        }

        /**
         * C-9.6-5: whether to release, for one later pull, a DM to us the router did not admit, whose bytes custody does not
         * hold (other bytes under the id from the same sender, or none: an original that came only as a LoRa compact copy,
         * or that custody evicted) and which no message row answers: a sender's re-seal of a DM whose original we dropped while the router
         * kept the id marked. Any such drop qualifies — a downgrade refusal the gates settled, a failure that armed no
         * reopen, a floored reset's backlog, a refused reopen guard, a radio copy that re-marked the id after the guard
         * lapsed. Settled or accounted now, it would never open. Held back until the dedup window and a round have passed,
         * then pulled again, when the router admits it and it opens (its ✓✓ is the ordinary one); true while it is held. A
         * copy still not admitted at that retry is final: false, and the caller accounts it in memory. So is one met while
         * the scope's set is full: a set a hostile contact can fill evicts nothing, so no blob leaves it unaccounted.
         *
         * An [untested] copy is held back the same way, opened here or not: a duplicate of a DM we hold, the sealed-again
         * test's to take, whose hand-off to that test failed (the router's queue full or not yet running). It is pulled once
         * more past the dedup window, admitted then, and tested (the session-set contract §4, "every route reaches the
         * test"). It is due only once the dedup window has passed **and** the seen-copy queue has room again ([seenCopyRoom]):
         * released by the queue's own drain, never by a schedule, so while a flood keeps the queue full it is not pulled at
         * all, and once the flood stops it goes through. Unlike C-9.6-5's one retry, a copy met untested again at that pull is
         * held again in the same entry, waiting for the window and the drain once more: a sustained flood keeps it held,
         * never accounted untested. What bounds it is the set itself: [BLOB_SET_MAX] per scope, evicting nothing (a copy met
         * while it is full is accounted at once and counted), [pruneHeldBack] when the spool's listing drops the blob, and the
         * scope's own retention. An exact copy (bytes custody keeps) is pulled again past its wait like any other.
         */
        private suspend fun holdBack(
            scope: Scope,
            idHex: String,
            env: RelayEnvelope,
            untested: Boolean = false,
        ): Boolean {
            val now = clock()
            val due =
                synchronized(heldBack) { heldBack[scope.idHex]?.get(idHex) }
            if (due != null) return if (untested && due <= now) holdAgain(scope, idHex, env, now) else retryDue(scope, idHex, due, now)
            if (!untested && openedHere(env.senderId, env.id)) return false
            val taken =
                synchronized(heldBack) {
                    val held = heldBack.getOrPut(scope.idHex) { LinkedHashMap() }
                    (held.size < BLOB_SET_MAX).also { room ->
                        if (room) {
                            held[idHex] = now + SeenSet.DEFAULT_TTL_MS + tickIntervalMs
                            if (untested) untestedHeld.getOrPut(scope.idHex) { HashSet() }.add(idHex)
                        }
                    }
                }
            if (!taken) {
                metrics.onSpoolHeldBackFull()
                log("${SpoolUrl.host(url)}: re-seal ${env.id.take(LOG_HASH_CHARS)} accounted unheld: the held-back set is full")
                return false
            }
            metrics.onSpoolResealHeldBack()
            log("${SpoolUrl.host(url)}: re-seal ${env.id.take(LOG_HASH_CHARS)} from ${env.senderId.take(LOG_HASH_CHARS)} held back")
            return true
        }

        /** An untested copy met untested again at its retry: held again, in the entry it already holds (the set doesn't grow). */
        private fun holdAgain(
            scope: Scope,
            idHex: String,
            env: RelayEnvelope,
            now: Long,
        ): Boolean {
            synchronized(heldBack) {
                heldBack[scope.idHex]?.let { held -> if (idHex in held) held[idHex] = now + SeenSet.DEFAULT_TTL_MS + tickIntervalMs }
                // An entry first held for C-9.6-5 and now untested waits for the queue's room like any untested hold.
                untestedHeld.getOrPut(scope.idHex) { HashSet() }.add(idHex)
            }
            metrics.onSpoolResealHeldBack()
            log("${SpoolUrl.host(url)}: re-seal ${env.id.take(LOG_HASH_CHARS)} untested again: held back once more")
            return true
        }

        /** A held-back copy met again: still waiting (true) until [due], then its one retry, which leaves the set (false). */
        private fun retryDue(
            scope: Scope,
            idHex: String,
            due: Long,
            now: Long,
        ): Boolean {
            if (due > now) return true
            synchronized(heldBack) { forgetHeld(scope.idHex, idHex) }
            return false
        }

        /**
         * Whether a copy the router didn't admit may be held back (C-9.6-5): a DM to us, from the sender custody holds under
         * its id when custody holds one ([rowSender]).
         */
        private suspend fun holdable(
            admitted: Boolean,
            env: RelayEnvelope,
            rowSender: String?,
        ): Boolean = !admitted && dmToUs(env) && (rowSender == null || rowSender == env.senderId)

        /** Whether [env] is a DM addressed to this phone: the one frame C-9.6-5 holds back. */
        private suspend fun dmToUs(env: RelayEnvelope): Boolean =
            env.type == FrameType.CHAT && env.group == null && env.recipientId == selfId()

        /** Drops held-back ids the spool's listing no longer names: unlisted, they can never be pulled again. */
        private fun pruneHeldBack(
            scopeHex: String,
            live: Set<String>,
        ) {
            synchronized(heldBack) {
                heldBack[scopeHex]?.keys?.retainAll(live)
                untestedHeld[scopeHex]?.retainAll(live)
            }
            synchronized(waitingOpen) {
                waitingOpen[scopeHex]?.keys?.retainAll(live)
                rePulled[scopeHex]?.retainAll(live)
            }
        }

        /**
         * [scopeHex]'s held-back blob ids still inside their wait at [now] ([heldBack]): before their due time, or, held back
         * untested, past the room the seen-copy queue has ([seenCopyRoom]): the oldest due untested ids up to that room are
         * released, and the rest wait.
         */
        private fun heldBackFor(
            scopeHex: String,
            now: Long,
        ): Set<String> {
            var room = seenCopyRoom()
            return synchronized(heldBack) {
                val untested = untestedHeld[scopeHex].orEmpty()
                heldBack[scopeHex]
                    ?.filter { (id, due) ->
                        when {
                            due > now -> true
                            id !in untested -> false
                            room > 0 -> false.also { room-- }
                            else -> true
                        }
                    }?.keys
                    ?.toSet()
                    .orEmpty()
            }
        }

        /** [scopeHex]'s held-back blob ids past their wait: every held id not in [waiting]. */
        private fun heldBackDue(
            scopeHex: String,
            waiting: Set<String>,
        ): Set<String> = synchronized(heldBack) { heldBack[scopeHex]?.keys?.minus(waiting).orEmpty() }

        /** Drops [idHex] from [scopeHex]'s held-back set and its untested mark; called under [heldBack]'s lock. */
        private fun forgetHeld(
            scopeHex: String,
            idHex: String,
        ) {
            heldBack[scopeHex]?.remove(idHex)
            untestedHeld[scopeHex]?.remove(idHex)
        }

        /**
         * The commons door (§7.4). A post is authenticated by exactly the carry gate every frame meets —
         * pinned key, signature byte-exact — but delivered through [deliverCommons], never
         * [deliver]: the router's door relays onto the radios and custodies, and a commons post does
         * neither. The one thing the gate cannot say is *why* it refused, so a sender we have not pinned
         * yet is asked about first and the post parked for the profile that is on its way — every member
         * keeps one live in the room — rather than quarantined for the life of the connection.
         */
        @Suppress("LongParameterList") // the commons door's inputs; a parameter object would only relocate them
        private suspend fun acceptCommonsPost(
            scope: Scope,
            conversationId: String,
            idHex: String,
            blobId: ByteArray,
            opened: ScopeFrames.Opened,
            source: Source,
            countPark: Boolean,
        ): Accept {
            val sender = opened.env.senderId
            if (sender == selfId()) {
                // Our own frame pulled back: a reaction our newer one superseded in the outbox, which the spool keeps
                // to its TTL, or anything of ours after a leave and rejoin. It is accounted, never applied (our rows
                // hold its effect or a newer one; a rejoin does not bring our own posts back) — and never parked: we
                // pin no key for ourselves, so it would wait for a profile that never pins and then be quarantined,
                // and our own room would never read converged.
                if (account(scope.idHex, idHex, blobId)) metrics.onSpoolAccounted()
                return Accept.DELIVERED
            }
            if (!hasKey(sender)) {
                if (!countPark || park(scope.idHex, idHex)) return Accept.PARKED
                return refuse(scope, idHex, source)
            }
            val post = WireCodec.decodePayload<CommonsPost>(opened.env.payload)
            if (post == null || !canCarry(opened.wire, opened.env)) return refuse(scope, idHex, source)
            unpark(scope.idHex, idHex)
            metrics.onSpoolPulled()
            deliverCommons(opened.env, post, conversationId, SPOOL_SOURCE_PREFIX + url)
            metrics.onSpoolBridged()
            onCommonsMember(conversationId, sender)
            // Never custodied, so never in `local`: accounted unconditionally, or the room never converges.
            if (account(scope.idHex, idHex, blobId)) metrics.onSpoolAccounted()
            return Accept.DELIVERED
        }

        /** Counts a park for [blobIdHex]; false once it has waited [MAX_PARK_ROUNDS] tries and should be given up on. */
        private fun park(
            scopeHex: String,
            blobIdHex: String,
        ): Boolean =
            synchronized(parked) {
                val waiting = parked.getOrPut(scopeHex) { LinkedHashMap() }
                while (waiting.size >= BLOB_SET_MAX) waiting.remove(waiting.keys.first())
                val tries = (waiting[blobIdHex] ?: 0) + 1
                waiting[blobIdHex] = tries
                tries <= MAX_PARK_ROUNDS
            }

        private fun unpark(
            scopeHex: String,
            blobIdHex: String,
        ) {
            synchronized(parked) { parked[scopeHex]?.remove(blobIdHex) }
        }

        /**
         * Records that [scope]'s own peer was recently on this plane, if [env] is evidence of that.
         *
         * Three conditions, and all matter. The frame must be authored by the peer the scope is *of* — our
         * own frames and (in a group scope) any other member's say nothing about this one. The blob must not be one
         * this device uploaded ([OwnUploads.byUs], ADR 2026-11.b9q8): we push the peer's own frames into our pair scope,
         * and pulling one back after a restart or a custody sweep is our upload coming home. And it must pass
         * [isPresenceEvidence], because a spool holds blobs for 48 h and a client pulls whatever it lacks
         * whenever it next connects, so a scope yields old frames as a matter of course; without the age
         * rule, one backlog pull would mark a peer present that has not opened the app in a week.
         *
         * Two stamps. [peerSeenAt], the presence dot's, is *our* clock at the moment we accepted it, not the frame's
         * `sentAt`, so a single linger reads correctly downstream — the same shape as `LoraMeshTransport.lastHeardAt`.
         * [peerLiveAt], the routes', needs [isRouteEvidence]: a live `event` for a blob new to us (an honest spool
         * never fans a duplicate out, S-7.2-7, so a replayed one is held or accounted already) stamps our clock; any
         * other frame must be under 15 minutes old and stamps its own `sentAt`, so the cover counts from the evidence.
         */
        private suspend fun notePeerPresence(
            scope: Scope,
            env: RelayEnvelope,
            idHex: String,
            source: Source,
        ) {
            val peer = scope.peerId ?: return
            if (env.senderId != peer) return
            val host = SpoolUrl.host(url)
            if (ownUploads.byUs(scope.idHex, idHex)) {
                log("$host: ${peer.take(LOG_HASH_CHARS)} ${env.type} ${idHex.take(LOG_HASH_CHARS)} is our own upload, not presence")
                return
            }
            val now = clock()
            if (!isPresenceEvidence(env, now)) return
            peerSeenAt[scope.idHex] = now
            val live = source == Source.EVENT && !knownHere(scope, idHex, env, now)
            val route = isRouteEvidence(env, now, live)
            if (route) peerLiveAt.merge(scope.idHex, if (live) now else minOf(now, env.sentAt), ::maxOf)
            log(
                "$host: ${peer.take(LOG_HASH_CHARS)} seen via ${if (source == Source.EVENT) "event" else "pull"}, " +
                    "${env.type} age ${(now - env.sentAt) / MS_PER_S}s, ${if (route) "live" else "dot only"}",
            )
            republishPresence()
        }

        /**
         * Whether we already held [idHex]'s frame before this copy: live in custody, or accounted on this spool. An expired
         * row the sweep has not reached is not held (#400), so a re-send under its id with a fresh stamp is news.
         */
        private suspend fun knownHere(
            scope: Scope,
            idHex: String,
            env: RelayEnvelope,
            now: Long,
        ): Boolean = synchronized(accounted) { accounted[scope.idHex]?.containsKey(idHex) == true } || store.has(env.id, now)

        /**
         * A blob that failed validation or the carry gate. Quarantined only when *we pulled it* (spec
         * C-9.3-1): the invalid set exists to stop a re-pull loop, and an id we never asked for cannot
         * start one. Letting an unsolicited record into a bounded set would hand the spool a way to evict
         * the entries that matter — the same shape ADR 025 closed for `pull`.
         */
        private fun refuse(
            scope: Scope,
            idHex: String,
            source: Source,
        ): Accept {
            if (source == Source.PULL) quarantine(scope, idHex)
            return Accept.SKIPPED
        }

        private fun quarantine(
            scope: Scope,
            blobIdHex: String,
        ) {
            // Bounded like the accounted set, and for the same reason: a listing is refused past
            // `accountBound` (see [heal]), so what we can be asked to quarantine is what this can hold.
            if (remember(invalid, scope.idHex, blobIdHex, accountBound(scope.idHex))) metrics.onSpoolInvalid()
        }

        /**
         * Records [blobIdHex] under [scopeHex] in a bounded, oldest-first-evicting per-scope set. Returns
         * whether it was new — false means "already known", which is the skip signal for the invalid set
         * (§9.3: never re-pull, never re-count).
         */
        private fun remember(
            sets: ConcurrentHashMap<String, LinkedHashSet<String>>,
            scopeHex: String,
            blobIdHex: String,
            bound: Int = BLOB_SET_MAX,
        ): Boolean =
            synchronized(sets) {
                val set = sets.getOrPut(scopeHex) { LinkedHashSet() }
                while (set.size >= bound) set.remove(set.first())
                set.add(blobIdHex)
            }

        /**
         * Claims [blobIdHex] in the per-connection guard: false means another path already holds it.
         * Deliberately evicts nothing — a claim is not yet a delivery, and trimming here would let a
         * flood of garbage push genuine entries out before any of it was validated. [settle] trims once
         * the claim has become a delivery; [release] undoes a claim that did not.
         */
        private fun claim(
            scopeHex: String,
            blobIdHex: String,
        ): Boolean = synchronized(accepted) { accepted.getOrPut(scopeHex) { LinkedHashSet() }.add(blobIdHex) }

        private fun release(
            scopeHex: String,
            blobIdHex: String,
        ) {
            synchronized(accepted) { accepted[scopeHex]?.remove(blobIdHex) }
        }

        /**
         * Trims the guard to its bound, oldest first. Only ever removes settled deliveries: an in-flight
         * claim is by construction among the newest entries, and at most two can be in flight (the pump
         * and the worker are each serial), so a set over the bound has older entries than those to shed.
         */
        private fun settle(scopeHex: String) {
            synchronized(accepted) {
                val set = accepted[scopeHex] ?: return
                while (set.size > BLOB_SET_MAX) set.remove(set.first())
            }
        }

        /** A snapshot of [scopeHex]'s guard — copied under the lock, since the pump writes it concurrently. */
        private fun acceptedFor(scopeHex: String): Set<String> = synchronized(accepted) { accepted[scopeHex]?.toSet().orEmpty() }

        /**
         * Records [blobIdHex] as accounted for [scopeHex] (§9.6): folded into our local digest as if held,
         * and never pulled again. Bounded and oldest-first-evicting like [remember] — the bound is above a
         * full scope (`maxFrames` = 400), so eviction is the pathological case, not the ordinary one.
         * Returns whether it was new.
         */
        private fun account(
            scopeHex: String,
            blobIdHex: String,
            blobId: ByteArray,
            persistUntil: Long? = null,
        ): Boolean =
            synchronized(accounted) {
                val fold = accounted.getOrPut(scopeHex) { LinkedHashMap() }
                while (fold.size >= accountBound(scopeHex)) {
                    val evicted = fold.keys.first()
                    fold.remove(evicted)
                    if (onDisk[scopeHex]?.remove(evicted) == true) diskOps += SpoolAccountedLedger.Op.Delete(scopeHex, evicted)
                }
                val fresh = fold.put(blobIdHex, ScopeCrypto.fnv64(blobId)) == null
                if (fresh && persistUntil != null && onDisk.getOrPut(scopeHex) { HashSet() }.add(blobIdHex)) {
                    diskOps += SpoolAccountedLedger.Op.Put(scopeHex, blobIdHex, clock(), persistUntil)
                }
                fresh
            }

        /**
         * The accounted set's ceiling. Every blob in a commons is accounted (none is ever held), so its
         * bound must clear the room's pinned `maxFrames` with headroom, or a full room churns the set and
         * re-pulls posts it already has; every other scope keeps the §12 suggestion.
         */
        private fun accountBound(scopeHex: String): Int = maxOf(BLOB_SET_MAX, (pinnedBounds[scopeHex]?.maxFrames ?: 0) + ACCOUNT_HEADROOM)

        /** A spool-pinned bound held to our own ceilings: a room we could never list whole is not one we can heal. */
        private fun ScopeBounds.clamped() =
            ScopeBounds(
                maxFrames = maxFrames.coerceIn(1, MAX_PINNED_FRAMES),
                ttlMs = ttlMs.coerceAtLeast(1L),
                maxBlob = maxBlob.coerceIn(1, MAX_INBOUND_RECORD),
            )

        /** §12.2's suggested tombstone count bound — the most a conforming spool lists for a scope. */
        private fun tombstoneBound(maxFrames: Int): Int = maxOf(2 * maxFrames, MIN_TOMBSTONE_BOUND)

        /** A snapshot of [scopeHex]'s accounted set — copied under the lock, since `accept` runs off the pump. */
        private fun accountedFor(scopeHex: String): Map<String, Long> = synchronized(accounted) { accounted[scopeHex]?.toMap().orEmpty() }

        /** Drops accounted ids the spool's listing no longer names — they expired or were evicted there. */
        private fun pruneAccounted(
            scopeHex: String,
            live: Set<String>,
            known: Set<String>,
        ): Boolean =
            synchronized(accounted) {
                val dropped = accounted[scopeHex]?.keys?.filter { it in known && it !in live }.orEmpty()
                dropped.forEach { idHex ->
                    accounted[scopeHex]?.remove(idHex)
                    if (onDisk[scopeHex]?.remove(idHex) == true) diskOps += SpoolAccountedLedger.Op.Delete(scopeHex, idHex)
                }
                dropped.isNotEmpty()
            }

        /** Drops quarantined ids the spool's listing no longer names: unlisted, they can never be re-pulled. */
        private fun pruneInvalid(
            scopeHex: String,
            live: Set<String>,
            known: Set<String>,
        ): Boolean = synchronized(invalid) { invalid[scopeHex]?.removeAll { it in known && it !in live } == true }

        /** When [scopeHex]'s pushes may go again: a park ([refusedUntil]) or a push held back ([heldUntil]), whichever ends later. */
        private fun pushesHeldUntil(scopeHex: String): Long = maxOf(refusedUntil[scopeHex] ?: 0L, heldUntil[scopeHex] ?: 0L)

        /**
         * A push or an `aput` into [scope] while its stamp demand lasts, with no stamp to send (mining found none, or the worker
         * is stopping): nothing goes out, uncounted, and the scope's pushes wait [MIN_REFUSAL_PARK_MS]; its `sub` still goes, and
         * the demand's mark stands. Its next push mines again, unless a full search for that scope, day and bits came up empty
         * ([ExhaustedSearches]).
         */
        private fun heldBack(scope: Scope): PushOutcome {
            heldUntil[scope.idHex] = clock() + MIN_REFUSAL_PARK_MS
            log("${SpoolUrl.host(url)}: no stamp for ${scope.idHex.take(LOG_HASH_CHARS)}, its request held back")
            return PushOutcome.STOP
        }

        /**
         * Whether a refused PUSH or APUT was the spool asking for a stamp the request did not carry — then
         * the scope is marked [stampDemanded] and the next round sends one, with no error raised. A refusal
         * of a stamp that went out is stale or short (the spool's day or difficulty moved): the stamp is
         * dropped (the next ask is answered from the day's found stamp unless the relay raised its bits or the day changed,
         * when it searches), and the refusal stands as one.
         */
        private fun stampDemand(
            scopeHex: String,
            reply: SpoolReply.Failed,
            sent: PowStamp?,
        ): Boolean {
            if (reply.code != SpoolErrCode.POW) return false
            if (sent != null) {
                stamps.remove(scopeHex)
                return false
            }
            // Woken even when a shed marked the scope while this request was on its way:
            // the next round sends it stamped.
            stampDemanded.add(scopeHex)
            wake()
            return true
        }

        /**
         * A SUB's `err pow`: true when it was a first demand for a stamp the SUB did not carry, so the next pass re-SUBs with
         * one, unparked. Judged by the SUB's own send ([subSentUnderDemand]): one sent before any demand stood is a
         * first, whatever demand a push drew meanwhile. A refused stamp, or a SUB sent while a demand stood that we could not
         * meet (mining ran out of budget), falls through to the ordinary refusal — parked.
         */
        private fun demanded(
            scopeHex: String,
            stamped: Boolean,
            underDemand: Boolean,
        ): Boolean {
            if (stamped || underDemand) return false
            stampDemanded.add(scopeHex)
            wake()
            return true
        }

        /** A cached hashcash stamp for [scope], mined only once the spool demanded one ([stampDemanded], §8). */
        private fun stampFor(
            scope: Scope,
            bits: Int,
            sub: Boolean = false,
        ): PowStamp? {
            // A commons exists from the spool's boot, so it is never an unknown scope and never gated (§7.4): mining
            // for it would spend a phone's battery on a stamp the spool ignores. While a push's or an `aput`'s demand
            // lasts, though, every push and `aput` carries a stamp, a 0-bit one if the hello asked none; a SUB only on
            // a demand. After a shed, a push carries one already held, and none is mined.
            val asked = bits > 0 && scope.commonsId == null && scope.idHex in stampDemanded
            val now = clock()
            val held = stamps[scope.idHex]?.takeIf { SpoolPow.reusable(it.d, now) }
            if (!asked && (sub || !demands.live(scope.idHex))) return held.takeIf { !sub && scope.idHex in shedHere }
            if (held != null) return held
            val day = SpoolPow.utcDay(now)
            // Stops with this worker (a relay removed, the plane stopped or restarted): its stamp would never be sent.
            val alive = { job?.isActive == true && this@ScopeSync.session?.isActive == true }
            val n = searches.search(scope, day, bits.coerceAtLeast(0), now, alive) { log("${SpoolUrl.host(url)}: $it") } ?: return null
            return PowStamp(n = n, d = day).also { stamps[scope.idHex] = it }
        }
    }

    /**
     * Memoizes the deterministic seal per (scope, frame bytes). Keyed by the signature beside the id, never the id alone: a
     * re-seal of a DM keeps its id and carries new bytes, and keyed by id it took its custody original's blob, so the two
     * collapsed onto one and the re-seal was never pushed (C-4.4-19). Sealing is the only per-frame cost in a heal
     * round, and the result never changes — that is what makes the local blob-id set derivable on demand
     * instead of persisted, so this milestone needs no `forward_store` column and no DB migration.
     *
     * Only the blob id is kept, never the sealed bytes (the session-set contract §11, revision 109): sized for four scopes
     * per peer ([SEAL_CACHE_MAX]), a cache of whole blobs could reach hundreds of megabytes. A push seals the frame again.
     */
    private class SealCache(
        private val max: Int,
    ) : LinkedHashMap<String, ByteArray>(INITIAL_CACHE_CAPACITY, LOAD_FACTOR, true) {
        @Synchronized
        fun get(
            scope: Scope,
            carried: CarriedFrame,
        ): ByteArray =
            getOrPut("${scope.idHex}|${carried.envelope.id}|${hex(carried.sig)}") {
                ScopeFrames.seal(scope, carried.sig, carried.signed).blobId
            }

        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > max
    }

    /** How a blob reached [Worker.accept]: asked for by a `pull`, or pushed at us by a live `event`. */
    private enum class Source {
        PULL,
        EVENT,
    }

    /** What [Worker.accept] did with a blob. */
    private enum class Accept {
        /** Opened, authenticated and handed to a door. */
        DELIVERED,

        /** Already seen, quarantined, or refused — nothing more to do with it on this connection. */
        SKIPPED,

        /** A commons post whose author is not pinned yet: left unclaimed for a later try. */
        PARKED,

        /** A re-seal pulled inside the router's dedup window (C-9.6-5): released, and pulled again once it ends. */
        DEFERRED,
    }

    /** What the mesh bridge ([deliver], `MeshRouter.handleInbound`) did with one copy. */
    enum class Bridged {
        /** Admitted and run to the end. */
        ADMITTED,

        /** A duplicate handed on, or a refusal. */
        NOT_ADMITTED,

        /** A duplicate whose hand-off to the sealed-again test failed: held back and pulled again (the session-set contract §4). */
        UNTESTED,
    }

    companion object {
        /** Marks a frame as spool-sourced inbound; it names no peer, so it excludes nobody from the relay. */
        const val SPOOL_SOURCE_PREFIX = "spool:"

        /**
         * Whether an inbound frame's source names a spool rather than a neighbouring node — i.e. it crossed
         * the Internet plane, not a radio. The delivery tick reads this to say *how* a message got there,
         * and `MeshRouter`'s overhear suppression reads it to leave a spool copy out of the count — a relay
         * holding the frame says nothing about which radio neighbour heard it (ADR 2026-09.dcah, #84).
         * Nothing about carry or convergence may depend on it.
         */
        fun isSpoolSource(fromNodeId: String): Boolean = fromNodeId.startsWith(SPOOL_SOURCE_PREFIX)

        /**
         * The scope-table poll. Since ADR 2026-09.dcah every input with an event re-derives the table through
         * [onScopeTableChanged]; this is the net under the transitions only the calendar makes — a retiring DM
         * or group root's drain window closing, a pair scope's grace lapsing, a swept root. It was 15 s when
         * it was the only way a new scope was found.
         */
        private const val RECONCILE_INTERVAL_MS = 60_000L
        internal const val TICK_INTERVAL_MS = 60_000L

        /** At most this many spools are asked for a TURN credential per call (C-7.6-12: at most two TURN servers). */
        const val MAX_TURN_SPOOLS = 2

        /** How long a call waits on one spool's `turncred` before dialling without it. */
        const val TURN_ASK_MS = 3_000L
        private const val HANDSHAKE_TIMEOUT_MS = 20_000L
        private const val RECONNECT_JITTER_MS = 750L

        /** How often a worker with no route looks again, between the route changes that wake it at once. */
        private const val OFFLINE_RECHECK_MS = 60_000L

        /** The re-look for an attachment a round could not finish — the cadence the old reconcile gave every scope. */
        internal const val ATTACHMENT_RETRY_MS = 15_000L

        /** How long a settled attachment goes unasked-about before a timed round checks the spool still has it. */
        private const val ATTACHMENT_RECHECK_MS = 10 * 60_000L

        /**
         * How long after its post someone else's commons attachment the spool lacks keeps the short retry before it is
         * left to [ATTACHMENT_RECHECK_MS]: an author pushes its post and its chunks in the same round, so a reader
         * often asks first, and two minutes covers a slow upload without asking for a lost one all day.
         */
        private const val ABSENT_GRACE_MS = 2 * 60_000L

        /** How far short of the HELLO's TTL a commons SUB declares its own: the probe [answeredAsNoCommons] reads. */
        private const val PROBE_SHORTFALL_MS = 1L
        private const val MAX_RATE_WAIT_MS = 5_000L

        /** How long a scope the spool refused (`quota`, `pow`) waits before it is SUBbed again — the floor and the cap. */
        private const val MIN_REFUSAL_PARK_MS = 5 * 60_000L
        private const val MAX_REFUSAL_PARK_MS = 60 * 60_000L
        private const val DEFAULT_MAX_PULL = 64
        private const val DEFAULT_MAX_AGET = 32

        /** Attachments touched per (spool, scope) per round — one big image must not starve the rest. */
        private const val ATTACHMENTS_PER_ROUND = 4

        /**
         * Attachments *considered* per (spool, scope) per round. Larger than the round-trip budget
         * because a deferred one spends none of that budget but still costs two local reads — three
         * inside `AttachmentDeferPolicy.ACK_GRACE_MS`, where the grace asks a second question — so the
         * scan needs a bound of its own.
         */
        private const val ATTACHMENT_SCAN_PER_ROUND = 32

        /** Concurrent in-memory reassemblies per spool; each is bounded by `MAX_CHUNKS` (8 MiB). */
        private const val MAX_ASSEMBLIES = 2

        /** Used when a frame names an attachment but no mime; Coil sniffs the real format anyway. */
        private const val FALLBACK_MIME = "image/jpeg"
        private const val BLOB_SET_MAX = 512

        /** How much of an attachment's hash a log line names (as `MeshManager`'s blob lines do). */
        private const val LOG_HASH_CHARS = 8

        /** How long a group leave waits for the relays before the group is marked left ([pushGroupLeave]). */
        const val GROUP_LEAVE_PUSH_MS = 5_000L

        /** How many rounds a commons post waits for its author's profile before it is written off (§7.4). */
        private const val MAX_PARK_ROUNDS = 8

        /** Above a commons' pinned `maxFrames`, so a full room fits in the accounted set with room to spare. */
        private const val ACCOUNT_HEADROOM = 64

        private const val NANOS_PER_MS = 1_000_000L

        // How long a refunding run waits for the first table before leaving its refund pending ([onResealRun]).
        private const val FIRST_TABLE_WAIT_MS = 5_000L

        // [onScopeTableChanged]'s one pending key: a derivation reads every input, so every event is the same event.
        private const val TABLE_EVENT = "table"

        // Four scopes per peer (the session-set contract §11, revision 107), where 2,048 served one; ids only (revision 109).
        private const val SEAL_CACHE_MAX = 8_192
        private const val INITIAL_CACHE_CAPACITY = 64
        private const val LOAD_FACTOR = 0.75f

        /**
         * [SpoolStatus.lastError] when nothing answered: the URL could not be dialled at all, or the route
         * returned no response of any kind (`OkHttpSpoolDialer`'s `failureReason` — a timeout, DNS, a
         * refused or reset connection, no route). A validated-but-dead Wi-Fi presents exactly this way.
         */
        const val UNREACHABLE = "unreachable"

        /**
         * [SpoolStatus.lastError] when the socket opened and the spool never said hello inside
         * [HANDSHAKE_TIMEOUT_MS]. Client-minted, and distinct from [SpoolConnection.UNRESPONSIVE] on
         * purpose: that one retires when a request is answered, this one the moment a hello completes.
         */
        const val NO_HELLO = "no_hello"

        private const val MS_PER_S = 1_000L

        /**
         * [SpoolStatus.lastError] when a spool's listing named more ids than a conforming one can hold
         * for the scope (§12.2), so the round was refused rather than anchored on it. Client-minted, like
         * [UNREACHABLE]: no spool ever says this about itself.
         */
        const val OVERLONG_LISTING = "overlong_list"

        /** The floor of §12.2's tombstone count bound, `max(2 × maxFrames, 1024)`. */
        private const val MIN_TOMBSTONE_BOUND = 1024

        // How long an `aput`'s `err ticket` locks a relay's uploads, across its connections.
        private const val UPLOAD_LOCK_MS = 60 * 60_000L

        // How many times a group leave is pushed into a relay that parked its scope ([Worker.pushLeave]).
        private const val LEAVE_TRIES = 3
    }
}

/** What `settleBridged` knew of one accounted copy: whether the router admitted it, its ledger expiry, its sender's generation. */
private class WaitingCopy(
    val admitted: Boolean,
    val until: Long?,
    val generation: Long,
)

/**
 * A detached group-leave push ([ScopeSync.pushGroupLeave]) and the subscriptions it pins in [pins] (scope hex → pending pushes):
 * [pin] before the caller's tombstone can derive its scopes away, [run] the push, [release] once its job has ended, whether it
 * ran, threw, or was cancelled before it started.
 */
internal class LeavePush(
    private val hexes: List<String>,
    private val pins: ConcurrentHashMap<String, Int>,
    val run: suspend () -> Boolean,
) {
    private val released = AtomicBoolean(false)

    fun pin() = hexes.forEach { pins.merge(it, 1, Int::plus) }

    fun release() {
        if (released.compareAndSet(false, true)) hexes.forEach { hex -> pins.computeIfPresent(hex) { _, n -> (n - 1).takeIf { it > 0 } } }
    }
}

/**
 * Pins and launches each of [pushes] on [host], detached from the caller and from each other (one that throws ends no other),
 * and waits at most [boundMs] for the first to return true. Never cancels them: one still running when the bound passes runs
 * to its end on [host]. A [host] that is null or already cancelled takes no pin and pushes nothing; each push's pins go back
 * when its job ends, a job cancelled before it ran included.
 */
internal suspend fun firstWithin(
    host: CoroutineScope?,
    boundMs: Long,
    pushes: List<LeavePush>,
): Boolean {
    if (host == null || !host.isActive || pushes.isEmpty()) return false
    pushes.forEach { it.pin() }
    val took = CompletableDeferred<Boolean>()
    val jobs =
        pushes.map { push ->
            host
                .launch { if (runCatchingUnlessCancelled { push.run() }.getOrDefault(false)) took.complete(true) }
                .also { it.invokeOnCompletion { push.release() } }
        }
    host.launch {
        jobs.joinAll()
        took.complete(false)
    }
    return withTimeoutOrNull(boundMs) { took.await() } == true
}

/** How a run of [ScopeSync]'s `putChunks` went: the chunks put, those stored, and what ended it early, or null when it ran through. */
private class ChunkRun(
    val sent: Int,
    val stored: Int,
    val end: ChunkPut?,
)

/**
 * A relay's `err ticket` on an `aput` ([ScopeSync]'s `uploadsOn`): its [word], when on the pace clock, and the [ticket] the
 * connection had accepted when the `aput` went.
 */
private class UploadLock(
    val word: String,
    val at: Long,
    val ticket: HeldTicket?,
)

/** What one `aput` came to ([ScopeSync]'s `putChunk`). */
private enum class ChunkPut {
    /** Stored: the spool answered `ok`. */
    STORED,

    /** Refused in a way that leaves the next chunk worth trying. */
    NEXT,

    /** The rest of this attachment is not worth attempting on this connection now. */
    STOP,

    /** Refused `rate`, its hint waited out: worth one more put of the same chunk (S-6.4-4). */
    RATED,

    /** A stamp demanded of a put that carried none: counted, and put again with the stamp on the next round. */
    ASKED,

    /** Refused `err ticket` (but `size`): counted, the bytes went, and this relay's uploads lock. */
    LOCKED,

    /** Refused `pow` on a stamp it carried: counted, the stamp dropped and the scope parked; it goes again after. */
    STALE,

    /** Refused by a gate that asks us back (`quota`, a stamp refused, a lost subscription): not counted as sent. */
    GATED,

    /** The spool refused it `size` (S-7.6-31): too large for this relay under this ticket. */
    TOO_LARGE,

    /** Never sent: its scope had left the table at the send ([SpoolReply.Withheld]). Counted nowhere. */
    WITHHELD,
}

/**
 * Mines a stamp (§8, [SpoolPow.stamp] within [POW_BUDGET]) for (scope id, UTC day, bits): the counter found, a search that
 * ran its whole budget and found none, or one stopped because [alive] turned false.
 */
typealias StampMiner = (scopeId: ByteArray, day: Long, bits: Int, alive: () -> Boolean) -> Mined

/** What a stamp search came to ([StampMiner]). */
sealed interface Mined {
    /** The counter that meets the bits. */
    data class Found(
        val n: Long,
    ) : Mined

    /** The whole budget, and none. */
    data object Exhausted : Mined

    /** Ended early, its caller gone: says nothing of the stamp. */
    data object Stopped : Mined
}

/** Hashcash budget per stamp: ~67 M hashes, comfortably above the spec's 20-bit recommendation. */
private const val POW_BUDGET = 1L shl 26

internal fun mineStamp(
    scopeId: ByteArray,
    day: Long,
    bits: Int,
    alive: () -> Boolean,
): Mined {
    var stopped = false
    val n = SpoolPow.stamp(scopeId, day, bits, POW_BUDGET) { alive().also { if (!it) stopped = true } }
    return when {
        n != null -> Mined.Found(n)
        stopped -> Mined.Stopped
        else -> Mined.Exhausted
    }
}

/**
 * [push] up to [tries] times: again after one that failed while [parkEnd] names a park still to end, once it has ended
 * by [clock], waiting at most [maxWaitMs].
 */
internal suspend fun pushPastParks(
    tries: Int,
    maxWaitMs: Long,
    clock: () -> Long,
    parkEnd: () -> Long?,
    push: suspend () -> Boolean,
): Boolean {
    repeat(tries) {
        if (push()) return true
        val now = clock()
        val end = parkEnd()?.takeIf { at -> at > now } ?: return false
        delay((end - now).coerceAtMost(maxWaitMs))
    }
    return false
}

/** How one of a round's pushes ended: the round goes on, it met a `rate` (S-6.4-4), or the rest isn't worth trying. */
internal enum class PushOutcome { NEXT, RATED, STOP }

/** What a push's or an `aput`'s answer says of a stamp. */
internal enum class StampDemand {
    // Not a `pow`.
    NONE,

    // A demand of a request that carried no stamp: counted, and the request goes again with one.
    FIRST,

    // A stamp that went out, refused: it is dropped; the next ask takes the day's found stamp unless the relay raised its bits
    // or the day changed, when it searches.
    STALE,

    // A demand inside the hour of the last one: about the scope, so it parks and counts.
    REPEAT,
}

/**
 * [answer] as the scope reads it: a repeat stamp demand, or a repeat `not_subscribed` after a re-sub with no store
 * since ([resubbed]), is about the scope, not a lost subscription or a missing stamp, and parks.
 */
internal fun byScope(
    answer: PushAnswer,
    demand: StampDemand,
    resubbed: Boolean,
): PushAnswer = if (demand == StampDemand.REPEAT || (answer == PushAnswer.RESUB && resubbed)) PushAnswer.PARK else answer

/**
 * What a push or `aput` answer is, as the memo of what a relay was sent reads it. [counted] answers are attempts
 * whose bytes reached the relay; the rest keep their own bounds: a `rate` its back-off ([RateBackoff]), a gate that asks
 * us back its park or lock, a lost subscription its one re-sub.
 */
internal enum class PushAnswer(
    val counted: Boolean,
) {
    STORED(true),

    // Refused `rate`.
    RATE(false),

    // `quota`, `pow`, and a ticket on an `aput`: come back later.
    COME_BACK(false),

    // About the blob: `tombstoned`, `too_large`, `bad_id`, `malformed`, and a `conflict` on an `aput`.
    BLOB(true),

    // `not_subscribed`, the first time on a connection.
    RESUB(false),

    // About the scope or the connection: `internal`, every code not named, and a `ticket` or `conflict` on a push.
    PARK(true),

    // Closed or unanswered once the record went out.
    CLOSED(true),
}

/** [reply] as an [PushAnswer]; [aput] for an attachment chunk's. */
internal fun answerOf(
    reply: SpoolReply,
    aput: Boolean = false,
): PushAnswer {
    if (reply is SpoolReply.Ok) return PushAnswer.STORED
    if (reply !is SpoolReply.Failed) return PushAnswer.CLOSED
    return when (reply.code) {
        SpoolErrCode.RATE -> PushAnswer.RATE
        SpoolErrCode.QUOTA, SpoolErrCode.POW -> PushAnswer.COME_BACK
        SpoolErrCode.TOMBSTONED, SpoolErrCode.TOO_LARGE, SpoolErrCode.BAD_ID, SpoolErrCode.MALFORMED -> PushAnswer.BLOB
        SpoolErrCode.NOT_SUBSCRIBED -> PushAnswer.RESUB
        SpoolErrCode.TICKET -> if (aput) PushAnswer.COME_BACK else PushAnswer.PARK
        SpoolErrCode.CONFLICT -> if (aput) PushAnswer.BLOB else PushAnswer.PARK
        else -> PushAnswer.PARK
    }
}
