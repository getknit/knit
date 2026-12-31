package app.getknit.knit.ui.chatlist

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.MessageReceiptRepository
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PeerDirectory
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.ReactionRepository
import app.getknit.knit.data.commons.CommonsEntity
import app.getknit.knit.data.commons.CommonsRepository
import app.getknit.knit.data.draft.DraftEntity
import app.getknit.knit.data.draft.DraftRepository
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.data.message.ConversationKind
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.DeliveryPlane
import app.getknit.knit.data.message.GroupFace
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.reaction.ReactionHead
import app.getknit.knit.data.relay.RelayFacts
import app.getknit.knit.data.relay.RelayPlane
import app.getknit.knit.data.relay.planeFor
import app.getknit.knit.data.settings.ChatMutes
import app.getknit.knit.data.settings.ContactRequests
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.di.TRANSLATE_WIRED
import app.getknit.knit.identity.Identity
import app.getknit.knit.mesh.LoraRadioReached
import app.getknit.knit.mesh.MeshController
import app.getknit.knit.mesh.MeshPause
import app.getknit.knit.mesh.TransportHealth
import app.getknit.knit.mesh.lora.BoardKind
import app.getknit.knit.mesh.lora.LoraFacts
import app.getknit.knit.mesh.lora.LoraPlane
import app.getknit.knit.notifications.ChatMute
import app.getknit.knit.notifications.MuteFor
import app.getknit.knit.transfer.TransferManager
import app.getknit.knit.transfer.TransferState
import app.getknit.knit.ui.ConversationTable
import app.getknit.knit.ui.MeshRoomInputs
import app.getknit.knit.ui.chat.DeliveryStatus
import app.getknit.knit.ui.chat.roomFactsFor
import app.getknit.knit.ui.observeConversationTable
import app.getknit.knit.ui.whatsnew.WhatsNew
import app.getknit.knit.ui.whatsnew.WhatsNewEntry
import app.getknit.knit.ui.whatsnew.WhatsNewPolicy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * One row in the conversation list: the [Conversations.NEARBY] broadcast room ([isRoom] true), a
 * group chat ([isGroup] true, keyed by the group id, [title] is the group name, [avatarHash] its photo
 * or null for the glyph), or a 1:1 DM keyed by the peer's node id with the peer's [title]/[avatarHash].
 * [lastPreview]/[lastMessageAt] are null when the conversation has no messages yet, and a status notice
 * speaks for neither — except a direct-transfer row, which does both (see `rowFor`).
 *
 * [lastStatus] is how far that last message got, and is non-null **only when the last message is one of
 * ours** — the row's delivery tick. A thread whose newest message arrived from someone else (or which has
 * none, or whose newest is a status notice) has no tick: delivery isn't ours to report. [lastDeliveredVia]
 * qualifies a [DeliveryStatus.Delivered] tick with the plane its receipt crossed, exactly as the chat
 * bubble does.
 */
data class ConversationRow(
    val id: String,
    val title: String,
    val avatarHash: String?,
    val isRoom: Boolean,
    val isGroup: Boolean,
    // The other members a photo-less group draws as its avatar (`groupFaces`, ADR 2026-09.zapp); empty for
    // a DM, a room, or a group with fewer than two others, which wears a tinted glyph instead.
    val faces: List<GroupFace> = emptyList(),
    val lastPreview: String?,
    // The mark the row draws ahead of [lastPreview] when the words alone don't say what the line is: a direct
    // transfer's, or a translation's. The glyph itself stays in the UI layer; this only says which line it is.
    val previewMark: PreviewMark? = null,
    val lastMessageAt: Long?,
    val unreadCount: Int,
    val lastStatus: DeliveryStatus? = null,
    val lastDeliveredVia: DeliveryPlane = DeliveryPlane.Unknown,
    // The id of that last message when it is ours: what the view model asks the read receipts about.
    val lastMineId: String? = null,
    // The ` (Alias)` suffix already inside [title] when another known peer shares this DM peer's name
    // (ADR 058), so the row can draw it muted. Null for the room, groups, and an unambiguous name.
    val discriminator: String? = null,
    // The unsent text sitting in this thread's composer, but **only** when it is newer than [lastMessageAt]
    // — the row then reads "Draft: …" in italics in place of [lastPreview], the way Signal's does. Null
    // whenever there is no draft or the thread has moved on since it was typed, which is the honest reading:
    // the newest thing in the conversation is what the preview line is for.
    val draft: String? = null,
    // True for the Meshtastic room — the paired radio's primary channel. It is a room ([isRoom] is true too,
    // so it draws the room glyph), but unlike Nearby it *is* clearable: clearing it drops the history, and
    // the row itself stays only while a radio is bound (or history remains).
    val isBridged: Boolean = false,
    // When this chat's mute ends (ADR 2026-11.sp7k), null while it is not muted: the row draws the muted mark and a quiet
    // badge. Already judged live upstream (`ChatMute.active`), so a lapsed mute is null here.
    val mutedUntil: Long? = null,
)

/** The mark a row draws ahead of its preview line ([ConversationRow.previewMark]). */
sealed interface PreviewMark {
    /** A direct transfer's line: the feature's own mark, which no emoji looks like. */
    data object Transfer : PreviewMark

    /**
     * The reader's translation of the message, kept on its row, in the body's place as the bubble shows it (ADR
     * 2026-10.t2h6). [from] is the registry code of the language it was translated from, for the row's spoken summary.
     */
    data class Translated(
        val from: String,
    ) : PreviewMark
}

data class ChatListUiState(
    val conversations: List<ConversationRow> = emptyList(),
    // Number of pending message-request threads (stranger DM/group not yet accepted), for the top-bar badge.
    val requestCount: Int = 0,
    val neighborCount: Int = 0,
    // Radio health, so the connection header can distinguish "nobody nearby" from radios off/seized.
    val transportHealth: TransportHealth = TransportHealth.Healthy,
    // The Internet plane's state for the same header. [RelayPlane.Off] renders nothing, which is also the
    // default the plane ships in.
    val relayPlane: RelayPlane = RelayPlane.Off,
    // The LoRa plane's state for the same header — the board glyph beside the cloud; [LoraPlane.Off] renders nothing.
    val loraPlane: LoraPlane = LoraPlane.Off,
    // The radio-off warning banner to show (or null), already accounting for the user's dismissal.
    val radioWarning: RadioWarning? = null,
    // This identity was seen running on another phone since the user last dismissed the notice
    // (`SettingsStore.cloneSeenAt` past `cloneDismissedAt`, ADR 2026-09.ypcc): the sign-out banner.
    val cloneVisible: Boolean = false,
    // The mesh is paused from its notification until this wall-clock deadline (`SettingsStore.meshPausedUntil`,
    // still ahead of now): the off banner in its paused form, with Resume. Null while the mesh runs or is stopped.
    val pausedUntil: Long? = null,
    // The user stopped the mesh from its notification (`SettingsStore.meshEnabled` false) and nothing starts it
    // until they say so: the off banner in its stopped form, with Start. Outranks a pause.
    val meshStopped: Boolean = false,
    // First run: show the getting-started hint under the Nearby row. True only while there is nothing on
    // this screen to open — see the flag's computation in [state] for what retires it.
    val showGettingStarted: Boolean = false,
    // True only for the initial seed value (see [state]'s stateIn below), before the underlying Room +
    // DataStore + mesh flows have all first-emitted. The list shows a skeleton instead of a blank screen
    // for that ~1s cold-start gap. Defaults false so every real combine emission — and the previews —
    // render content; only the seed passes true.
    val isLoading: Boolean = false,
)

/**
 * Read-only projection of the conversation list. The per-conversation read watermarks
 * ([SettingsStore.lastReadAll]) are written by [app.getknit.knit.ui.chat.ChatViewModel] while a chat
 * is on screen; this VM only reads them to compute unread badges.
 *
 * Nothing here reads a thread, let alone the table. Every row comes from per-thread summaries
 * ([ConversationTable]: the newest speaking row, the sender set, the authored set) plus one indexed count
 * per drawn row for its badge, so the screen costs the same whether a thread holds ten messages or a
 * hundred thousand — which matters because an accepted thread is never trimmed.
 */
class ChatListViewModel(
    private val messages: MessageRepository,
    peers: PeerRepository,
    private val settings: SettingsStore,
    identity: Identity,
    private val meshManager: MeshController,
    private val groups: GroupRepository,
    private val drafts: DraftRepository,
    // Live direct-transfer state, for the one thing the persisted row cannot say: a record left non-terminal
    // by a process death. The chat card folds the same two sources the same way (`transferViewFor`).
    transfers: TransferManager,
    // The facts flow rather than the repository, for the reason spelled out on ChatViewModel's copy of this
    // parameter: the production flow is an infinite poller, which a test driving this VM with
    // `advanceUntilIdle()` could never let go idle.
    relayFacts: Flow<RelayFacts>,
    loraFacts: Flow<LoraFacts>,
    context: Context,
    // The joined commons (§7.4): a row per room from the join on, and the leave behind "delete". Nullable and
    // last so the positional test rigs still compile; production always passes it.
    private val commons: CommonsRepository? = null,
    // Reactions to our own messages, for the row a reaction heads (ADR 2026-10.59fu). Nullable and last for the
    // same reason as [commons].
    reactions: ReactionRepository? = null,
    // Settings › Chats › Translation, which shows a translation the reader made in its message's place; never on in a
    // build without translation (TRANSLATE_WIRED). A parameter so a test can turn it on in either build.
    translationOn: Flow<Boolean> = if (TRANSLATE_WIRED) settings.translationEnabled else flowOf(false),
    // Each board kind's own facts (`LoraStatusRepository.perKind`): each bridged room's row is drawn from its own kind's
    // binding, plane, slot-0 name and switch, never the bound kind's aggregate (ADR 2026-11.gsqu's Stage 6 amendment).
    // Null, as in the positional test rigs, reads [loraFacts] as its own kind's alone.
    loraRooms: Flow<Map<BoardKind, LoraFacts>>? = null,
    // Who has read our newest message in each thread (ADR 2026-11.z6jw). Nullable and last for the same reason
    // as [commons]; null reads as "nobody has read anything", so the tick stays at ✓✓.
    private val receipts: MessageReceiptRepository? = null,
    // The chats the user muted (ADR 2026-11.sp7k). Nullable and last for the same reason as [commons]; null marks no row
    // muted and offers no Mute.
    private val mutes: ChatMutes? = null,
    // The standing requests to add someone back, for the requests badge (ADR 2026-11.sc3w). Nullable and last for the
    // same reason as [commons]; null counts none.
    contactRequests: ContactRequests? = null,
) : ViewModel() {
    private val myNodeId = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch { myNodeId.value = identity.nodeId() }
    }

    // The settings-, group- and draft-shaped inputs, pre-combined so the outer combine stays at the 5-flow
    // typed overload. [bridgedChannel] is the newest heard post's channel in the Meshtastic room — the list
    // half of `meshRoomChannel`, read as one scalar rather than off the thread.
    internal data class ListInputs(
        val accepted: Set<String>,
        val groups: List<GroupEntity>,
        val drafts: Map<String, DraftEntity>,
        val transfers: Map<String, TransferState>,
        val bridgedChannel: String?,
        val commons: List<CommonsEntity> = emptyList(),
        /** Content filtering is on, so a flagged newest message previews as hidden (ADR 2026-10.9rh6). */
        val hideFlagged: Boolean = false,
        /** Per thread, the newest reaction someone made to a message we wrote (ADR 2026-10.59fu). */
        val reactions: Map<String, ReactionHead> = emptyMap(),
        /** Translation is on, so a newest message the reader translated previews as its translation (ADR 2026-10.t2h6). */
        val showTranslations: Boolean = false,
        /** Our DMs whose LoRa copy their radio acked (`MeshController.loraRadioReached`, ADR 040's 2026-10-31 amendment). */
        val radioReached: Map<String, LoraRadioReached> = emptyMap(),
        /** The live mutes, conversation id → when each ends (ADR 2026-11.sp7k). */
        val mutes: Map<String, Long> = emptyMap(),
        /** Who stands asking to be added back (ADR 2026-11.sc3w): a request each, folded into their thread's when one exists. */
        val requesters: Set<String> = emptySet(),
    )

    // Neighbor count + radio health + the (already-dismissal-aware) banner + Internet-plane state, folded
    // into one source.
    internal data class MeshStatus(
        val neighborCount: Int,
        val health: TransportHealth,
        val warning: RadioWarning?,
        /** See [ChatListUiState.cloneVisible]. */
        val cloneVisible: Boolean,
        /** See [ChatListUiState.pausedUntil]. */
        val pausedUntil: Long?,
        /** See [ChatListUiState.meshStopped]. */
        val meshStopped: Boolean,
        val relayPlane: RelayPlane,
        val loraPlane: LoraPlane,
        /** The Meshtastic room's own inputs, off its own kind's facts (the newest heard channel filled in at build). */
        val meshtasticRoom: MeshRoomInputs,
        /** The MeshCore room's own inputs, off its own kind's facts (ADR 2026-11.gsqu's Stage 6 amendment). */
        val meshcoreRoom: MeshRoomInputs = MeshRoomInputs.NO_BOARD,
    )

    // Reactions to our own messages, per thread — empty until our id is known, rather than holding the whole
    // list back for it. Blocked reactors are left out by the query, as their messages are by the table's.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val reactionHeads: Flow<Map<String, ReactionHead>> =
        combine(myNodeId, settings.blockedNodeIds.distinctUntilChanged()) { me, blocked -> me to blocked }
            .flatMapLatest { (me, blocked) ->
                if (me == null || reactions == null) flowOf(emptyMap()) else reactions.observeNewestOnOwn(me, blocked)
            }

    // Paired before the combine below rather than added to it: that combine sits on the typed five-flow
    // overload on purpose, and a sixth argument would drop it onto the untyped vararg one.
    // The LoRa radio-reached map rides here too: a row's tick reads it only for its own DM head.
    private val draftsAndTransfers =
        combine(drafts.all, transfers.states, reactionHeads, meshManager.loraRadioReached) { draftRows, live, heads, reached ->
            DraftsAndTransfers(draftRows, live, heads, reached)
        }

    private data class DraftsAndTransfers(
        val drafts: Map<String, DraftEntity>,
        val transfers: Map<String, TransferState>,
        val reactions: Map<String, ReactionHead>,
        val radioReached: Map<String, LoraRadioReached>,
    )

    // Grouped for the same reason: the joined commons, whether content filtering hides a flagged preview, whether
    // Translation is on, the live mutes, and who stands asking to be added back.
    private val roomsAndFilters =
        combine(
            commons?.observeAll() ?: flowOf(emptyList()),
            settings.contentFilteringEnabled.distinctUntilChanged(),
            translationOn.distinctUntilChanged(),
            mutes?.let { ChatMute.active(it.mutedUntil, System::currentTimeMillis) } ?: flowOf(emptyMap()),
            contactRequests?.standing?.map { standing -> standing.mapTo(HashSet()) { it.nodeId } }?.distinctUntilChanged()
                ?: flowOf(emptySet()),
        ) { rooms, hideFlagged, translated, muted, requesters -> RoomsAndFilters(rooms, hideFlagged, translated, muted, requesters) }

    private data class RoomsAndFilters(
        val rooms: List<CommonsEntity>,
        val hideFlagged: Boolean,
        val translated: Boolean,
        val mutes: Map<String, Long>,
        val requesters: Set<String>,
    )

    // Per-thread summaries for every conversation, blocked senders left out of each (so a blocked peer's
    // message never becomes a row's preview, and their DM thread is dropped below).
    private val table = messages.observeConversationTable(CHAT_LIST_KINDS, settings.blockedNodeIds, myNodeId)

    // De-duplicated where the source is DataStore-backed: those flows re-emit on every preferences write,
    // and an unchanged accepted set or channel name is no reason to rebuild the list.
    private val listInputs =
        combine(
            settings.acceptedConversations.distinctUntilChanged(),
            groups.observeGroups(),
            draftsAndTransfers,
            messages.observeNewestOriginChannel(Conversations.MESHTASTIC).distinctUntilChanged(),
            roomsAndFilters,
        ) { accepted, groupList, threads, channel, filters ->
            ListInputs(
                accepted,
                groupList,
                threads.drafts,
                threads.transfers,
                channel,
                filters.rooms,
                filters.hideFlagged,
                threads.reactions,
                showTranslations = filters.translated,
                radioReached = threads.radioReached,
                mutes = filters.mutes,
                requesters = filters.requesters,
            )
        }

    // Radio-off banner: which warning the per-radio statuses imply, and whether the user has dismissed it.
    // The critical AllRadiosOff warning is never stored in [dismissed], so it always shows (not dismissible).
    private val dismissed = MutableStateFlow<RadioWarning?>(null)

    private val rawWarning =
        meshManager.transportStatuses
            .map { radioWarningFor(it) }
            .distinctUntilChanged()

    private val visibleWarning =
        combine(rawWarning, dismissed) { warning, hidden ->
            if (warning != null && warning != hidden) warning else null
        }

    init {
        // Re-arm: when radios recover (warning clears), forget any prior dismissal so a later off-episode
        // shows the banner again.
        viewModelScope.launch { rawWarning.collect { if (it == null) dismissed.value = null } }
    }

    // Neighbor count + radio health + the banner folded into one source so the main state combine stays
    // within its five-flow arity.
    // Collapsed to the coarse plane state (and de-duped) before it reaches the combine: the facts flow
    // re-emits on scope-table churn this screen has no opinion about, and every such emission would
    // otherwise rebuild the whole conversation list.
    private val relayPlane =
        relayFacts.map { planeFor(it) }.distinctUntilChanged()

    // Same collapse for the LoRa plane: the facts also carry the DM switch and the battery, which this screen
    // never reads. The header's plane is the bound kind's (the aggregate); each bridged room's row reads its own kind's
    // plane, slot-0 name and switch, which decide whether the row exists and what it is called.
    private val loraRoom =
        combine(loraFacts, loraRooms ?: loraFacts.map { mapOf(it.board to it) }) { bound, perKind ->
            Triple(
                bound.plane,
                MeshRoomInputs.of(roomFactsFor(BoardKind.MESHTASTIC, perKind)),
                MeshRoomInputs.of(roomFactsFor(BoardKind.MESHCORE, perKind)),
            )
        }.distinctUntilChanged()

    // The clone notice is two persisted stamps, so it survives a restart and a mesh that is off; paired with
    // the relay plane to keep the combine below on its typed five-flow overload.
    private val cloneVisible =
        combine(settings.cloneSeenAt, settings.cloneDismissedAt) { seen, dismissed -> seen > dismissed }
            .distinctUntilChanged()

    // The pause deadline the service is honouring, read by the one rule every surface shares: a value already
    // behind the clock is not a pause. The stop flag is the notification's Stop, which `KnitApp` honours by
    // not starting the service. Folded with the two banners above; while the mesh is off either way the radio
    // warning is withheld, because a stopped transport keeps the last health it reported and "Bluetooth is
    // off" under "Mesh paused" would be stale twice over.
    private val pausedUntil =
        settings.meshPausedUntil
            .map { MeshPause.activeDeadline(it, System.currentTimeMillis()) }
            .distinctUntilChanged()

    private val meshStopped = settings.meshEnabled.map { !it }.distinctUntilChanged()

    /** The four banner inputs, named, so the status combine below keeps its typed five-flow overload. */
    private data class Banners(
        val warning: RadioWarning?,
        val cloneVisible: Boolean,
        val pausedUntil: Long?,
        val meshStopped: Boolean,
    )

    private val banners =
        combine(visibleWarning, cloneVisible, pausedUntil, meshStopped) { warning, clone, paused, stopped ->
            val off = stopped || paused != null
            Banners(if (off) null else warning, clone, if (stopped) null else paused, stopped)
        }

    private val meshStatus =
        combine(
            meshManager.neighborCount,
            meshManager.transportHealth,
            banners,
            relayPlane,
            loraRoom,
        ) { count, health, banners, plane, (loraPlane, meshtastic, meshcore) ->
            MeshStatus(
                count,
                health,
                banners.warning,
                banners.cloneVisible,
                banners.pausedUntil,
                banners.meshStopped,
                plane,
                loraPlane,
                meshtastic,
                meshcore,
            )
        }

    /** Everything one emission of [state] is built from — the five combined sources, named. */
    internal data class Snapshot(
        val table: ConversationTable,
        val inputs: ListInputs,
        val directory: PeerDirectory,
        val lastReadAll: Map<String, Long>,
        val mesh: MeshStatus,
        // Settings › Chats › Read receipts: off, no row shows a read tick (reciprocal).
        val readsShown: Boolean = false,
    )

    // `mapLatest` because the fold ends in one small query per drawn row (the unread count), and a newer
    // snapshot — every write to the messages table is one — should cancel a stale fold rather than queue
    // behind it. The Room-backed sources re-emit on every write on purpose (see `observeConversationTable`);
    // an emission that changes nothing is deduplicated by the StateFlow, so the screen never recomposes for it.
    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<ChatListUiState> =
        combine(
            table,
            listInputs,
            peers.observeDirectory(),
            combine(settings.lastReadAll.distinctUntilChanged(), settings.readReceiptsEnabled.distinctUntilChanged()) { read, on ->
                read to on
            },
            meshStatus,
        ) { table, inputs, directory, (lastReadAll, readsShown), mesh ->
            Snapshot(table, inputs, directory, lastReadAll, mesh, readsShown)
        }.mapLatest { snapshot -> ChatListAssembler(context, snapshot).build().withUnread(snapshot).withReadTicks(snapshot) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatListUiState(isLoading = true))

    /**
     * Who a short-range radio of ours sees right now ([MeshController.neighbors], `Reach.Direct`): a DM row's avatar
     * dot, the same evidence as the Contacts dot. Its own flow, like [whatsNew]: the list's combine has no arity to
     * spare, and a neighbour coming or going should not refold every row and re-count every badge.
     */
    val onlineIds: StateFlow<Set<String>> =
        meshManager.neighbors
            .map { peers -> peers.mapTo(HashSet()) { it.nodeId } }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /**
     * The announcement the list's card offers, or null ([WhatsNewPolicy]). Its own flow rather than a field of
     * [state]: it changes once in a release, and the list's combine has no arity to spare for it.
     */
    val whatsNew: StateFlow<WhatsNewEntry?> =
        settings.whatsNewRecord
            .map { WhatsNewPolicy.cardFor(WhatsNew.latest, it, System.currentTimeMillis()) }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        // One visit to the list: the card's clock starts on the first and retires it after enough of them.
        WhatsNew.latest?.let { latest ->
            viewModelScope.launch { settings.noteWhatsNewOpen(latest.id, System.currentTimeMillis()) }
        }
    }

    /** The card's close button, and its "See what's new" before the route opens: either way it is read. */
    fun dismissWhatsNew() {
        WhatsNew.latest?.let { latest -> viewModelScope.launch { settings.markWhatsNewSeen(latest.id) } }
    }

    /**
     * Fills each drawn row's unread badge from one indexed count per thread: ordinary messages newer than
     * the thread's read watermark that are not ours (a heard Meshtastic post counts — it sits in our sender
     * column by convention, but somebody else said it) and not from a blocked sender. Until our own id
     * resolves, count nothing as unread so our own messages aren't miscounted. Rows the list does not draw
     * — pending requests — are never counted.
     */
    private suspend fun ChatListUiState.withUnread(snapshot: Snapshot): ChatListUiState {
        val me = snapshot.table.me ?: return this
        return copy(
            conversations =
                conversations.map { row ->
                    val since = snapshot.lastReadAll[row.id] ?: 0L
                    row.copy(unreadCount = messages.countUnreadIn(row.id, since, me, snapshot.table.blocked))
                },
        )
    }

    /**
     * Lifts each row whose newest message is ours and delivered to [DeliveryStatus.Read] once it has been read (ADR
     * 2026-11 read receipts): by the DM's peer, or by every current member of the group — the chat bubble's own rule, so
     * the two ticks never disagree. One indexed query per such row, and none while the setting is off. The rows re-fold
     * on every receipt, since recording one always writes the message's tick column (`MessageReceiptRepository.record`).
     */
    private suspend fun ChatListUiState.withReadTicks(snapshot: Snapshot): ChatListUiState {
        val readers = receipts ?: return this
        val me = snapshot.table.me ?: return this
        if (!snapshot.readsShown) return this
        val rosters =
            snapshot.inputs.groups.associate { group ->
                group.groupId to GroupMembersStore.decode(group.members).filterNot { it == me }
            }
        return copy(
            conversations =
                conversations.map { row ->
                    val id = row.lastMineId
                    if (row.lastStatus != DeliveryStatus.Delivered || id == null || row.isRoom) return@map row
                    val expected = if (row.isGroup) rosters[row.id].orEmpty() else listOf(row.id)
                    if (expected.isEmpty()) return@map row
                    val read = readers.readersOf(id)
                    if (read.containsAll(expected)) row.copy(lastStatus = DeliveryStatus.Read) else row
                },
        )
    }

    /**
     * Hides the currently-shown radio-off banner. Only the dismissible warnings (Bluetooth/Wi-Fi/Location off) are
     * recorded — the critical [RadioWarning.AllRadiosOff] is intentionally not dismissible, so a request to
     * dismiss it is ignored. A recorded dismissal is forgotten once the radios recover (see the re-arm
     * collector), so a later off-episode shows the banner again.
     */
    fun dismissRadioWarning() {
        state.value.radioWarning
            ?.takeIf { it != RadioWarning.AllRadiosOff }
            ?.let { dismissed.value = it }
    }

    /**
     * Hides the "also active on another phone" banner — the user says the other phone is gone. Persisted:
     * only a twin frame stamped after this moment brings it back (`mesh/CloneWatch`), so a custody re-serve
     * of what the other phone published before it was wiped stays quiet.
     */
    fun dismissClone() {
        viewModelScope.launch { settings.setCloneDismissedAt(System.currentTimeMillis()) }
    }

    /**
     * Ends a pause early — the banner's Resume. Only the store is written: `MeshService` follows the key and
     * raises the radios itself, and a service that is not running comes up unpaused on its next start.
     */
    fun resumeMesh() {
        viewModelScope.launch { settings.setMeshPausedUntil(null) }
    }

    /**
     * Turns the mesh back on after the notification's Stop — the banner's Start. Only the flag is written:
     * `KnitApp`'s route effect keys on it and starts the service, so there is one starter, and a reboot
     * honours the same flag through `BootReceiver`.
     */
    fun startMesh() {
        viewModelScope.launch { settings.setMeshEnabled(true) }
    }

    /** Whether a row's menu offers Mute at all: false in a rig that wires no mutes. */
    val canMute: Boolean = mutes != null

    /** Mutes [conversationId]'s notifications for [span] (ADR 2026-11.sp7k); the row's mark follows from the store. */
    fun mute(
        conversationId: String,
        span: MuteFor,
    ) {
        val store = mutes ?: return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            store.mute(conversationId, span.deadline(now), now)
        }
    }

    /** Ends [conversationId]'s mute. */
    fun unmute(conversationId: String) {
        val store = mutes ?: return
        viewModelScope.launch { store.unmute(conversationId) }
    }

    /**
     * Deletes a conversation locally: clears its messages (DM/group/Nearby/bridged room) and, for a group,
     * hard-deletes the group row so it leaves the list but can be re-added by a future group frame. Sends
     * nothing over the mesh and leaves custody alone; the list updates from the underlying flows.
     */
    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            // An unsent line belongs to the thread it was typed in, and goes when the thread does.
            drafts.clear(conversationId)
            when (Conversations.kindFor(conversationId)) {
                ConversationKind.GROUP -> {
                    // The next group frame may bring it back, so no decline an earlier crash left may stand (#386).
                    settings.declined.lift(conversationId)
                    groups.delete(conversationId)
                }

                // The rooms are cleared, not removed: Nearby's row is always built, and the Meshtastic room's
                // stays only while a radio is bound — the honest way to say "not interested" in a channel that
                // arrives unasked. Cleared posts don't come back: custody still holds them, so no peer's
                // digest re-serves them, and every copy expires on the frame's own stamp.
                ConversationKind.NEARBY, ConversationKind.MESHTASTIC, ConversationKind.MESHCORE, ConversationKind.DM -> {
                    messages.deleteByConversation(conversationId)
                }

                // A commons goes as a whole — the room, its key, its history — and its relay is told to stop
                // subscribing it now rather than at the next tick.
                ConversationKind.COMMONS -> {
                    commons?.leave(conversationId)
                    meshManager.refreshRelays()
                }
            }
        }
    }

    private companion object {
        /**
         * The rows that may stand as a thread's last one — its preview line, its time, its place in the
         * list. Status notices may not; a direct-transfer row and a call's record are the exceptions, for the
         * reasons `ChatListAssembler.rowFor` sets out.
         */
        val CHAT_LIST_KINDS =
            setOf(
                MessageEntity.KIND_NORMAL,
                MessageEntity.KIND_FILE_TRANSFER,
                MessageEntity.KIND_CALL,
                MessageEntity.KIND_APP_UPDATE_REQUEST,
            )
    }
}
