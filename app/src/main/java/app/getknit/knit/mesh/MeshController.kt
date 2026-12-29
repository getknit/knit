package app.getknit.knit.mesh

import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.mesh.lora.meshcore.MeshcoreHandle
import app.getknit.knit.mesh.protocol.Album
import app.getknit.knit.mesh.protocol.DeclaredLangs
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.StyleSpan
import app.getknit.knit.mesh.spool.MoveResult
import app.getknit.knit.mesh.spool.SpoolStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/**
 * The app-facing surface of the mesh: the reads (nearby presence, radio health, typing) plus the
 * send/lifecycle actions the UI ViewModels, the foreground [MeshService], and the notification/debug
 * entry points use. Extracted as an interface over [MeshManager] (ARCHITECTURE_REVIEW #15) so those
 * callers bind a narrow seam a test can fake, instead of the concrete orchestrator (which drags in the
 * whole DI graph — transport, repos, crypto, DTN services). [MeshManager] is the only production impl.
 *
 * The `sendChat` defaults live here (an override may not restate them), so every caller must reach the
 * mesh through this interface to get them — which is why all consumers inject `MeshController`, not the
 * concrete class.
 */
@Suppress("TooManyFunctions") // the app's whole mesh surface behind one seam; splitting it would only scatter it
interface MeshController {
    /** Number of nearby peers for the UI status header — the smoothed **short-range** reachable set. */
    val neighborCount: StateFlow<Int>

    /**
     * Nearby peers — everything in the app that says *nearby*, *online* or *connected*. The smoothed
     * reachable set restricted to the **short-range** planes (BLE/NAN), because only those sight the peer's
     * *own* radio. A long-range plane's sighting is not proximity and not even necessarily the peer: LoRa
     * keys presence on the frame **author**, and a gateway puts other people's frames on air, so a peer
     * with no board at all can be "reachable over LoRa" (ADR 044). Those live in [reachable] instead.
     */
    val neighbors: StateFlow<Set<Peer>>

    /**
     * Every peer we can currently reach over *any* plane — [neighbors] plus the long-range ones. Strictly a
     * superset. Read only through `ui/Reach.kt`'s tiers (Diagnostics' sections, the Profile status line), to
     * separate a direct connection from relay reach; anything asking "is this peer here" wants [neighbors].
     * Defaulted for the fakes.
     */
    val reachable: StateFlow<Set<Peer>> get() = neighbors

    /**
     * Peers whose own recent frames reached us over the radio mesh through *another* phone, each with when we
     * last heard one and the neighbour that handed it over ([RelayedPresence], ADR 2026-10.fw8g). Raw stamps:
     * read only through `indirectPeers`, which applies the linger, and only by `ui/Reach.kt`'s tiers. Evidence
     * of the peer's traffic, never a route — nothing may send, relay or custody by it. Defaulted for the fakes.
     */
    val heardIndirectly: StateFlow<Map<String, RelayedHeard>> get() = NO_RELAYED

    /**
     * The [TransportKind]s that count as short-range, so the UI can tell a proximity tag from a relay one
     * without restating [MeshTransport.shortRange]. Defaulted for the fakes.
     */
    val shortRangeKinds: Set<TransportKind> get() = TransportKind.entries.toSet()

    /** Radio health for the Diagnostics screen (Healthy vs Degraded). */
    val transportHealth: StateFlow<TransportHealth>

    /** Per-radio status for the Diagnostics screen (Bluetooth vs Wi-Fi Aware: health + link/nearby counts). */
    val transportStatuses: StateFlow<List<TransportStatus>>

    /** nodeId → the radios each node is reachable over, so Diagnostics can tag a node BLE / NAN. */
    val peerTransports: StateFlow<Map<String, Set<TransportKind>>>

    /**
     * nodeId → what protects each live link to it, by plane ([LinkSecurity], ADR 2026-11.8mhs), for the Diagnostics
     * chip on a node row. Presentation only. Defaulted for the fakes: no link.
     */
    val linkSecurity: StateFlow<Map<String, Map<TransportKind, LinkSecurity>>> get() = NO_LINKS_BY_KIND

    /**
     * Whether this phone holds a presence key of its own to hand its direct contacts (ADR 2026-11.xp6d), for the
     * Diagnostics line under *This device*. Only whether: the key, its generation and when it was minted never leave the
     * mesh layer, since a generation dates a rotation and so a removal or a block. Defaulted for the fakes: none.
     */
    val ownPresenceKeyHeld: StateFlow<Boolean> get() = NO_OWN_PRESENCE_KEY

    /** conversationId → the set of peers currently shown as "typing" there, for the chat UI. */
    val typing: StateFlow<Map<String, Set<String>>>

    /**
     * The files streaming in on a live link right now, by key, with how far each has got
     * ([MeshTransport.arrivingFiles], #115) — the chat's attachment progress. A cold poll of the links
     * ([arrivalTicker]): it reads them only while collected, so a chat collects it only while an attachment it
     * shows is still on its way. Defaulted for the fakes.
     */
    val arrivals: Flow<Map<String, ArrivingFile>> get() = flowOf(emptyMap())

    /**
     * Our DMs whose compact LoRa copy their recipient's board acked, by row id ([LoraRadioReached], ADR 040's 2026-10-31
     * amendment): the chat's "reached their LoRa radio" between ✓ and ✓✓. In memory only and bounded; an entry outlives
     * its ✓✓ on purpose — every reader lets `received` win. Defaulted for the fakes.
     */
    val loraRadioReached: Flow<Map<String, LoraRadioReached>> get() = flowOf(emptyMap())

    /** Starts the mesh engine (called by the foreground [MeshService]). */
    fun start()

    /** Stops the mesh engine and tears down the session. */
    fun stop()

    /** Triggers an immediate rescan/reconnect (heartbeat/motion) and sweeps stale carry. */
    fun heal()

    /**
     * Runs the spool group-root mint pass now (`docs/SPOOL_PROTOCOL.md` §3.2) instead of waiting for the
     * next [heal]: C-3.2-2 says the preferred minter mints *immediately*, and the creator of a group is
     * that minter — but nothing in the creation path used to ask, so a brand-new group sat off the
     * Internet plane ("Not covered by relays yet") until a heartbeat, a motion trigger or a foreground
     * resume happened along.
     *
     * Deliberately narrower than [heal], which is the whole background-survival basket: a group creation
     * is a UI action, and forcing a radio rescan/reconnect out of one would disturb the very links about
     * to carry that group's first message. Idempotent — the pass re-derives what is due.
     */
    fun mintGroupRoots()

    /** Tears down and re-establishes the transport (e.g. after Bluetooth toggles back on). */
    fun restart()

    /**
     * Diagnostics' "Try again" for a Wi-Fi Aware plane that stopped initiating data paths because doing so
     * kept dropping the phone's Wi-Fi (`TransportStatus.initiatorHeld`, ADR 2026-09.m8kc). Forwarded to the
     * transport whether or not the mesh is started — the durable half must clear either way. Default no-op
     * for fakes.
     */
    fun releaseInitiatorHold() {}

    /**
     * The Internet (spool) plane's live state — one entry per configured spool, each carrying its scopes'
     * convergence. Empty when the plane is off, unconfigured, or absent from the build. Read-only
     * observability for Diagnostics and the debug bridge; the digests here are the only way to see a
     * scope diverging at a spool, since nothing else in the UI reflects the plane.
     */
    fun spoolStatus(): List<SpoolStatus> = emptyList()

    /**
     * The relay host names a free account request or a free key's ticket ask is running for right now (docs/VOICE_CALLS.md
     * C-7.6-35): the debug bridge's `asking`. Empty without tickets.
     */
    fun freeTicketAsking(): Set<String> = emptySet()

    /**
     * Whether an upload of ours waits at relay [host] for want of a files ticket (C-7.6-27 amended): the only time a free
     * key asks, so the debug bridge's `nextAskAt` for one. False without tickets.
     */
    fun freeTicketWaiting(host: String): Boolean = false

    /**
     * Moves the Knit Anywhere account held for relay [host] to this phone (docs/VOICE_CALLS.md C-7.6-44): the person's
     * act, once, never retried. Unavailable without tickets.
     */
    suspend fun moveAnywhereHere(host: String): MoveResult = MoveResult.Unavailable

    /**
     * Per-peer DM ratchet state, for diagnosing a session that will not recover. Debug-only observability:
     * every gate in the reset path returns silently, so from outside there is no way to tell a peer whose
     * heuristic has not fired from one we hold no prekey for — states that look identical and need opposite
     * remedies. Empty when the mesh is not running.
     */
    suspend fun ratchetState(): List<RatchetPeerState> = emptyList()

    /**
     * A contact card for [peerId] was imported and its key pinned: register the intro handshake
     * (`IntroSync.want`) and ask the radio mesh for the peer's profile (`KeyExchange.want`), so the sealed
     * intro goes out the moment the peer's prekey is known — from a flood, a LoRa beacon, or the spool pair
     * scope. Idempotent; a no-op for a peer whose session is already confirmed.
     */
    suspend fun importContact(peerId: String) {}

    /**
     * The contact [peerId] was removed: withdraw a pending contact-card intro (`IntroSync.cancel`), so its
     * re-sends stop and its pair scope drops. Nothing else — never the ratchet session, custody or the key
     * pin (ADR 2026-09.adgd); the narrow name keeps it that way. Idempotent.
     */
    suspend fun cancelIntro(peerId: String) {}

    /**
     * The contact [peerId] was removed: drop the DM scope anchor a backup would carry for them (`DmScopeAnchors`,
     * ADR 2026-11.dgj2), so no backup taken from now on can reach their scope. Nothing else moves. Idempotent.
     */
    suspend fun dropScopeAnchor(peerId: String) {}

    /**
     * The user declined [peerId]'s request — a DM request's Delete, or Dismiss on a request to add them back: what this
     * phone keeps of the peer's inits for a restore (the session set's answered-init record, contract §3) goes with it,
     * as `BlockListWatch` or a contact's removal takes it. Local only, no frame; cheap on the caller's thread, the file
     * rewrite
     * runs off it. Idempotent; never throws.
     */
    fun forgetDeclinedRequest(peerId: String) {}

    /** Where the contact-card intro with [peerId] stands, or null when none is pending or recently confirmed. */
    fun introState(peerId: String): Flow<IntroState?> = flowOf(null)

    /**
     * Seals and floods a session reset to [peerId] with **no** heuristic in front of it — no distinct-frame
     * threshold, no per-peer time floor. The escape hatch for a pair already wedged before a fix shipped:
     * the recovery path only runs when the heuristic fires, and a pair that cannot produce countable
     * failures never gets there. Returns null on success, or why it declined.
     */
    suspend fun forceRatchetReset(peerId: String): String? = "mesh not running"

    /**
     * Edits our own message [messageId] to [text] (ADR 2026-12.awwd): its words, their [mentions] and [styles] (indexed
     * against exactly [text], as for [sendChat]) and the [declared] languages, applied to our row first and then sent as
     * an edit frame, numbered one past the row's last. [draftTranslatedFrom] as for [sendChat]. A message that has not
     * left this phone yet is rewritten in place instead ([EditOutcome.Rewritten]). Refused when
     * [app.getknit.knit.data.message.EditRules.canEdit] says no, or the words are blank, hold a position or are flagged.
     * The default refuses: a controller with no mesh has nothing to edit.
     */
    suspend fun editMessage(
        messageId: String,
        text: String,
        mentions: List<Mention> = emptyList(),
        styles: List<StyleSpan> = emptyList(),
        declared: DeclaredLangs = DeclaredLangs.NONE,
        draftTranslatedFrom: String? = null,
    ): EditOutcome = EditOutcome.Refused

    /**
     * Whether the Nearby room's filter refuses [text] as a post, as [sendChat] refuses it there (ADR 2026-10.9rh6). Asked
     * before an album's first picture goes (ADR 2026-12.tpnz): its caption rides on the last picture, and a refusal found
     * only there left the others sent without it. Sends nothing. The default refuses nothing.
     */
    suspend fun refusesRoomText(text: String): Boolean = false

    /**
     * Composes a chat message (optionally with an ingested image [attachment]), stores it locally, and
     * floods it. [recipientId] null + null [group] is the broadcast room; a node id is a 1:1 DM; a non-null
     * [group] is a group message. Returns false without sending if on-device filtering flags [text].
     *
     * [styles] is the body's formatting (ADR 2026-10.p95v), indexed against exactly this [text]: the send normalises
     * it against [text] and never rebases it, so a caller that trims or clamps the draft rebases first
     * (`StyleSpans.rebase`). [declared] is the body's language and the language its author reads, each only when not
     * implied (ADR 2026-10.t2h6's 2026-10-29 amendment): cleartext on a room post, sealed with the rest otherwise.
     * [draftTranslatedFrom] is the language the draft was in when [text] is the composer's translation of it: kept on
     * our own row for the reader's language (the 2026-11-02 amendment), never on the wire.
     *
     * [frameId] is the message's id when the caller minted it ([app.getknit.knit.mesh.protocol.FrameId.new]) so it
     * knows the row it will read back — the debug USB control's `send` — and is minted here when null. It must be a
     * canonical frame id this phone minted for this send, never one a peer or a host chose.
     *
     * [album] is this picture's place in the album one pick sent (ADR 2026-12.tpnz): each picture is its own message,
     * sent in index order, and the tag rides with it (sealed, or cleartext in the room) only beside an image attachment;
     * null for anything sent alone.
     */
    suspend fun sendChat(
        text: String,
        attachment: AttachmentStore.Ingested? = null,
        mentions: List<Mention> = emptyList(),
        recipientId: String? = null,
        group: GroupInfo? = null,
        replyTo: ReplyRef? = null,
        styles: List<StyleSpan> = emptyList(),
        declared: DeclaredLangs = DeclaredLangs.NONE,
        draftTranslatedFrom: String? = null,
        frameId: String? = null,
        album: Album? = null,
    ): Boolean

    /**
     * Puts a post typed in a **bridged board room** ([conversationId]: the Meshtastic room,
     * [app.getknit.knit.data.message.Conversations.MESHTASTIC], or the MeshCore room,
     * [app.getknit.knit.data.message.Conversations.MESHCORE_PUBLIC]) on this phone's own board's public channel — the
     * room's own kind's board, never whichever is bound (ADR 2026-11.gsqu's Stage 6 amendment) — and stores it locally
     * once the board has queued it. Nothing crosses Knit's mesh: the post is not flooded, not custodied, and never handed
     * to another phone.
     *
     * Separate from [sendChat] rather than a conversation id passed to it: `sendChat` reads the destination
     * off `recipientId`/`group`, so a room id handed to it would be taken for a peer node id and minted as a
     * DM addressed to nobody. The default refuses with [PublicPostRefusal.NO_BOARD], which is what a fake and
     * a build without the LoRa plane both want; so does any other thread.
     *
     * [consented] is the MeshCore board name the composer's consent decision was made under (the face's `handle`, ADR
     * 2026-11.f4d3): the MeshCore room refuses [PublicPostRefusal.NAME_CHANGED] unless it is the board's name now, since the
     * firmware puts that name in front of the post. The Meshtastic room ignores it.
     *
     * [reply] is a MeshCore room reply whose prefix [text] starts with (ADR 2026-11.gsqu's 2026-12-05 amendment): the post
     * airs [text] whole, and our row keeps the words after the prefix with the reply's quote, as a Knit reply's row does.
     */
    suspend fun sendPublicPost(
        conversationId: String,
        text: String,
        consented: MeshcoreHandle? = null,
        reply: PublicPostReply? = null,
    ): PublicPostOutcome = PublicPostOutcome.Refused(PublicPostRefusal.NO_BOARD)

    /**
     * Posts [text] in the commons [conversationId] (docs/SPOOL_PROTOCOL.md §7.4): signed, stored, and handed
     * to the Internet plane for the one relay that runs the room — never the radios. An [attachment] goes key-less,
     * its bytes sealed under the room's key chunk by chunk (§4.5) and pushed by the room's own pass. False when the
     * room is not one this device has joined. [styles], [declared] and [draftTranslatedFrom] as [sendChat] takes them,
     * [styles] indexed against [text]. [album] as [sendChat] takes it.
     */
    suspend fun sendCommons(
        conversationId: String,
        text: String,
        mentions: List<Mention>,
        replyTo: ReplyRef?,
        attachment: AttachmentStore.Ingested? = null,
        styles: List<StyleSpan> = emptyList(),
        declared: DeclaredLangs = DeclaredLangs.NONE,
        draftTranslatedFrom: String? = null,
        frameId: String? = null,
        album: Album? = null,
    ): Boolean = false

    /**
     * Toggles this device's [emoji] reaction on [messageId] in the commons [conversationId] (add, replace or, on the
     * emoji already chosen, retract) and posts it into the room for every member to read — the spool only, never the
     * radios. False when the emoji is refused or the room is not one this device has joined.
     */
    suspend fun sendCommonsReaction(
        conversationId: String,
        messageId: String,
        emoji: String,
    ): Boolean = false

    /** The relay list or a joined commons changed: re-derive the scope table now rather than at the next tick. */
    fun refreshRelays() {}

    /** Floods a group metadata update (e.g. a rename) immediately, independent of any chat message. */
    suspend fun sendGroupUpdate(group: GroupInfo)

    /** Floods a signed `groupleave` frame announcing that we've left [groupId]. */
    suspend fun sendGroupLeave(groupId: String)

    /**
     * Leaves [groupId] whole: [sendGroupLeave], then the local tombstone (`GroupRepository.leave`), which purges the
     * group's root and ratchet state. Not cancellable once begun, so a caller that goes away mid-leave can't leave the
     * group told but kept.
     */
    suspend fun leaveGroup(groupId: String)

    /**
     * Toggles this device's emoji reaction on [messageId] and floods the change — sealed when the
     * target conversation can carry it ([recipientId] for a DM thread, [group] for a group thread;
     * both null = broadcast room, always cleartext). The caller passes the thread context it already
     * holds, like [sendChat]; the manager never re-derives it from the message row. Ignored (logged) when
     * [emoji] is blank or exceeds `TextLimits.REACTION`.
     */
    suspend fun sendReaction(
        messageId: String,
        emoji: String,
        recipientId: String? = null,
        group: GroupInfo? = null,
    )

    /**
     * Toggles this device's [emoji] reaction on [messageId], a post in the MeshCore room, in MeshCore One's form (ADR
     * 2026-11.gsqu's 2026-11-21 amendment): an add or a change airs `@[name]{emoji}\n{tag}` on the room's own board as a
     * room post, under the same consent and [consented] name as [sendPublicPost]; tapping the emoji already chosen removes
     * it on this phone only, since nothing on the air can retract one. A refusal leaves the reaction as it was. Never a
     * Knit frame. The default refuses, as [sendPublicPost]'s does.
     */
    suspend fun sendMeshcoreReaction(
        messageId: String,
        emoji: String,
        consented: MeshcoreHandle?,
    ): MeshcoreReactionOutcome = MeshcoreReactionOutcome.Refused(PublicPostRefusal.NO_BOARD)

    /** Broadcasts a best-effort "now typing" cue for [conversationId] to nearby peers. */
    suspend fun sendTyping(conversationId: String)

    /**
     * The person saw [messageIds] (rows on screen in a foreground chat, or the notification's Mark read): the mesh keeps
     * each one that is someone else's conversational message in a DM or a private group, while the read-receipts setting
     * is on and the author's pinned profile reads them, and tells its author (ADR 2026-11.z6jw, `ReadSync`). Anything else is
     * dropped here, so a caller may pass every id it saw. Never throws; durable once it returns.
     */
    suspend fun onMessagesRead(messageIds: Collection<String>)

    /**
     * The contact [nodeId] was removed: every read still owed to them is forgotten, so nothing tells a removed contact
     * which of their messages were read (ADR 2026-11.z6jw; reads already told stay told). Local only — no frame, no
     * session, custody or key pin moves. Idempotent; never throws.
     */
    suspend fun forgetReadsFor(nodeId: String) {}

    /**
     * The user's "Tap to download" on attachment [hash] (ADR 2026-10.js2p): approves a fetch the Bluetooth download
     * limit held to Wi-Fi Aware, and fetches it now over any plane. Kept on the message rows, so it outlives a restart.
     */
    suspend fun downloadAttachment(hash: String)
}

/**
 * One peer's DM ratchet state, as the reset path sees it — each field is a gate that can silently stop a
 * wedged session from recovering (see [MeshController.ratchetState]).
 *
 * [capRatchet], [peerPrekeyId] and [peerPrekeyPinned] are the peer material an X3DH initiation needs: with
 * any of them missing we can never re-establish from this side, no matter what the peer sends us.
 * [lastResetSentAt] is the per-peer floor's anchor, [confirmed] says whether the session is one the scope
 * table will even export, and [sendEpoch] moving while the peer still cannot read us is the signature of a
 * split brain rather than a missing session.
 */
class RatchetPeerState(
    val peerId: String,
    val name: String,
    val capRatchet: Boolean,
    val peerPrekeyId: Int?,
    val peerPrekeyPinned: Boolean,
    val hasSession: Boolean,
    val confirmed: Boolean,
    val sendEpoch: Int,
    val lastResetSentAt: Long,
    /** The era stamp both peers converge on — two devices disagreeing here are in different eras. */
    val establishedAt: Long = 0L,
    val weAreInitiator: Boolean = false,
    val highestPeAcked: Int = 0,
    /** First 8 hex of SHA-256(root): comparable across devices without exposing the root itself. */
    val rootHash: String? = null,
    val prevRootExpiresAt: Long = 0L,
    /** Whether the resolved-init idempotence anchor is set ([RatchetEngine.SessionState.peerInitEphPub]). */
    val hasPeerInitAnchor: Boolean = false,
    /**
     * Set while `prevRoot` is our own init, lost to a race and reclaimable once the peer answers it
     * ([RatchetEngine.SessionState.prevRootOwnInitAt], rule C, ADR 2026-10.4mjm): that init's own stamp.
     */
    val prevRootOwnInitAt: Long? = null,
    /** Our surviving local epoch privs for this peer, most recently minted first, as (epoch, createdAt). */
    val localEpochs: List<Pair<Int, Long>> = emptyList(),
    /**
     * The session set's view of this peer (ADR 2026-12.p57z, `RatchetSessions.debugSet`): each session's short id, kind,
     * state and side, the send session first, the dropped count, the standing and the owed declaration. Null outside the
     * set; for a peer in it the fields above are its send session's (the bridge's classical row).
     */
    val sessionSet: String? = null,
)

/** [MeshController.linkSecurity]'s default: no live link to anyone. */
private val NO_LINKS_BY_KIND: StateFlow<Map<String, Map<TransportKind, LinkSecurity>>> = MutableStateFlow(emptyMap())

/** [MeshController.ownPresenceKeyHeld]'s default: no key. */
private val NO_OWN_PRESENCE_KEY: StateFlow<Boolean> = MutableStateFlow(false)
