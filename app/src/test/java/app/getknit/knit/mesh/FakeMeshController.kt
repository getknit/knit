package app.getknit.knit.mesh

import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.mesh.protocol.Album
import app.getknit.knit.mesh.protocol.DeclaredLangs
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.ReplyRef
import app.getknit.knit.mesh.protocol.StyleSpan
import app.getknit.knit.mesh.spool.SpoolStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Shared in-memory [MeshController] fake for ViewModel tests. Its read members are public
 * [MutableStateFlow]s a test pushes to (drive the radio banner, nearby set, typing map, …); its action
 * methods record their calls/arguments so a test can assert what the VM routed to the mesh.
 *
 * Promoted out of `DiagnosticsViewModelTest` (ARCHITECTURE_REVIEW #15) so every VM test binds the same
 * narrow mesh seam instead of the un-constructable [MeshManager] — mirrors the shared [FakeLoopTransport]
 * fixture living in this same test package.
 */
class FakeMeshController : MeshController {
    override val neighborCount = MutableStateFlow(0)
    override val neighbors = MutableStateFlow<Set<Peer>>(emptySet())

    /**
     * The full reach set (long-range planes included) — a superset of [neighbors] in production, but its own
     * flow here so a test can put a peer on LoRa without claiming a radio ever saw it.
     */
    override val reachable = MutableStateFlow<Set<Peer>>(emptySet())

    /** Radio-mesh relay stamps (ADR 2026-10.fw8g), raw like production's — the reader applies the linger. */
    override val heardIndirectly = MutableStateFlow<Map<String, RelayedHeard>>(emptyMap())

    /** The proximity planes, as a two-radio phone reports them; a test may narrow or widen it. */
    override var shortRangeKinds: Set<TransportKind> = setOf(TransportKind.Bluetooth, TransportKind.WifiAware)
    override val transportHealth = MutableStateFlow(TransportHealth.Healthy)
    override val transportStatuses = MutableStateFlow<List<TransportStatus>>(emptyList())
    override val peerTransports = MutableStateFlow<Map<String, Set<TransportKind>>>(emptyMap())

    /** What protects each live link, by node and plane (ADR 2026-11.8mhs); a test puts a link in it. */
    override val linkSecurity = MutableStateFlow<Map<String, Map<TransportKind, LinkSecurity>>>(emptyMap())

    /** Whether the phone holds an own presence key (ADR 2026-11.xp6d). */
    override val ownPresenceKeyHeld = MutableStateFlow(false)
    override val typing = MutableStateFlow<Map<String, Set<String>>>(emptyMap())

    /** What the links report streaming in; a state flow, so `advanceUntilIdle()` idles where a real poll would not. */
    override val arrivals = MutableStateFlow<Map<String, ArrivingFile>>(emptyMap())

    /** Which of our DMs their LoRa radio acked (ADR 040's 2026-10-31 amendment); a test puts a row id in it. */
    override val loraRadioReached = MutableStateFlow<Map<String, LoraRadioReached>>(emptyMap())

    var startCount = 0
    var stopCount = 0
    var healCount = 0
    var mintGroupRootsCount = 0
    var restartCount = 0

    /** One recorded [sendChat] call, in the order it was made. */
    data class SentChat(
        val text: String,
        val attachment: AttachmentStore.Ingested?,
        val mentions: List<Mention>,
        val recipientId: String?,
        val group: GroupInfo?,
        val replyTo: ReplyRef?,
        val styles: List<StyleSpan> = emptyList(),
        val declared: DeclaredLangs = DeclaredLangs.NONE,
        val draftTranslatedFrom: String? = null,
        val frameId: String? = null,
        val album: Album? = null,
    )

    val sentChats = mutableListOf<SentChat>()

    /** Bodies passed to [sendPublicPost] — the bridged rooms' own origination path, never [sendChat]. */
    val sentPublicPosts = mutableListOf<String>()

    /** The room each of [sentPublicPosts] was posted in, in order (ADR 2026-11.gsqu's Stage 6: routed by room). */
    val sentPublicPostRooms = mutableListOf<String>()

    /** The MeshCore name each of [sentPublicPosts] was consented under, in order (ADR 2026-11.f4d3); null outside that room. */
    val sentPublicPostHandles = mutableListOf<app.getknit.knit.mesh.lora.meshcore.MeshcoreHandle?>()

    /** The reply each of [sentPublicPosts] carried for our own row's card, in order; null for a plain post. */
    val sentPublicPostReplies = mutableListOf<PublicPostReply?>()
    val sentGroupUpdates = mutableListOf<GroupInfo>()
    val sentGroupLeaves = mutableListOf<String>()
    val sentReactions = mutableListOf<Pair<String, String>>()
    val sentTyping = mutableListOf<String>()

    /** Hashes passed to [downloadAttachment], in order — the bubble's "Tap to download" (ADR 2026-10.js2p). */
    val downloadedAttachments = mutableListOf<String>()

    /** Peers passed to [forgetReadsFor], in order — a contact removal's read-receipt half. */
    val forgottenReads = mutableListOf<String>()

    override suspend fun forgetReadsFor(nodeId: String) {
        forgottenReads += nodeId
    }

    /** Each [onMessagesRead] call's ids, in call order. */
    val messagesRead = mutableListOf<List<String>>()

    override suspend fun onMessagesRead(messageIds: Collection<String>) {
        messagesRead += messageIds.toList()
    }

    override suspend fun downloadAttachment(hash: String) {
        downloadedAttachments += hash
    }

    /** Peers passed to [cancelIntro], in order — a contact removal's one mesh call. */
    val cancelledIntros = mutableListOf<String>()

    override suspend fun cancelIntro(peerId: String) {
        cancelledIntros += peerId
    }

    /** When false, [sendChat] records the call but returns false (simulates the moderator flagging the text). */
    var sendChatResult = true

    /** Answers for the next [sendChat] calls, one each, ahead of [sendChatResult]: a refusal part way through an album. */
    val sendChatResults = ArrayDeque<Boolean>()

    /** The words the Nearby room's filter refuses: [refusesRoomText] answers by them, and a room [sendChat] refuses them. */
    val refusedRoomTexts = mutableSetOf<String>()

    /** Runs as each [sendChat] begins, before it is recorded: a case holds a send here to leave the screen part way. */
    var beforeSendChat: suspend (SentChat) -> Unit = {}

    override suspend fun refusesRoomText(text: String): Boolean = text in refusedRoomTexts

    /** The same, for [sendPublicPost]: the room moderator screens a public-channel post too. */
    var publicPostOutcome: PublicPostOutcome = PublicPostOutcome.Queued

    /** What [spoolStatus] answers — the Internet plane, as Diagnostics and the relay screen read it. */
    var spools: List<SpoolStatus> = emptyList()

    override fun spoolStatus(): List<SpoolStatus> = spools

    override fun start() {
        startCount++
    }

    override fun stop() {
        stopCount++
    }

    override fun heal() {
        healCount++
    }

    override fun mintGroupRoots() {
        mintGroupRootsCount++
    }

    override fun restart() {
        restartCount++
    }

    var releaseInitiatorHoldCount = 0

    override fun releaseInitiatorHold() {
        releaseInitiatorHoldCount++
    }

    override suspend fun sendChat(
        text: String,
        attachment: AttachmentStore.Ingested?,
        mentions: List<Mention>,
        recipientId: String?,
        group: GroupInfo?,
        replyTo: ReplyRef?,
        styles: List<StyleSpan>,
        declared: DeclaredLangs,
        draftTranslatedFrom: String?,
        frameId: String?,
        album: Album?,
    ): Boolean {
        val chat = SentChat(text, attachment, mentions, recipientId, group, replyTo, styles, declared, draftTranslatedFrom, frameId, album)
        beforeSendChat(chat)
        sentChats += chat
        val refused = recipientId == null && group == null && text in refusedRoomTexts
        return !refused && (sendChatResults.removeFirstOrNull() ?: sendChatResult)
    }

    override suspend fun sendPublicPost(
        conversationId: String,
        text: String,
        consented: app.getknit.knit.mesh.lora.meshcore.MeshcoreHandle?,
        reply: PublicPostReply?,
    ): PublicPostOutcome {
        sentPublicPosts += text
        sentPublicPostReplies += reply
        sentPublicPostRooms += conversationId
        sentPublicPostHandles += consented
        return publicPostOutcome
    }

    /** Every commons post handed over, as (conversationId, text). */
    val sentCommons = mutableListOf<Pair<String, String>>()
    var sendCommonsResult = true

    override suspend fun sendCommons(
        conversationId: String,
        text: String,
        mentions: List<Mention>,
        replyTo: ReplyRef?,
        attachment: AttachmentStore.Ingested?,
        styles: List<StyleSpan>,
        declared: DeclaredLangs,
        draftTranslatedFrom: String?,
        frameId: String?,
        album: Album?,
    ): Boolean {
        sentCommons += conversationId to text
        sentCommonsAlbums += album
        sentCommonsAttachments += attachment
        sentCommonsStyles += listOf(styles)
        sentCommonsDeclared += declared
        return sendCommonsResult
    }

    /** The attachment each [sendCommons] carried, in order (null for text alone). */
    val sentCommonsAttachments = mutableListOf<AttachmentStore.Ingested?>()

    /** The styles each [sendCommons] carried, in order (empty for an unformatted post). */
    val sentCommonsStyles = mutableListOf<List<StyleSpan>>()

    /** What each commons post declared about its language (ADR 2026-10.t2h6), in order. */
    val sentCommonsDeclared = mutableListOf<DeclaredLangs>()

    val sentCommonsAlbums = mutableListOf<Album?>()

    /** Whether a screen asked the plane to re-derive its scope table (a commons joined or left). */
    var relaysRefreshed = false

    override fun refreshRelays() {
        relaysRefreshed = true
    }

    override suspend fun sendGroupUpdate(group: GroupInfo) {
        sentGroupUpdates += group
    }

    override suspend fun sendGroupLeave(groupId: String) {
        sentGroupLeaves += groupId
    }

    /** The groups [leaveGroup] left, in order. */
    val leftGroups = mutableListOf<String>()

    /** Awaited inside [leaveGroup] before it completes, so a test can hold a leave mid-way. */
    var leaveGate: CompletableDeferred<Unit>? = null

    override suspend fun leaveGroup(groupId: String) {
        sendGroupLeave(groupId)
        leaveGate?.await()
        leftGroups += groupId
    }

    override suspend fun sendReaction(
        messageId: String,
        emoji: String,
        recipientId: String?,
        group: GroupInfo?,
    ) {
        sentReactions += (messageId to emoji)
    }

    /** MeshCore room reactions passed to [sendMeshcoreReaction], as (message, emoji, consented handle), in order. */
    val sentMeshcoreReactions =
        mutableListOf<Triple<String, String, app.getknit.knit.mesh.lora.meshcore.MeshcoreHandle?>>()

    /** What [sendMeshcoreReaction] answers. */
    var meshcoreReactionOutcome: MeshcoreReactionOutcome = MeshcoreReactionOutcome.Queued

    override suspend fun sendMeshcoreReaction(
        messageId: String,
        emoji: String,
        consented: app.getknit.knit.mesh.lora.meshcore.MeshcoreHandle?,
    ): MeshcoreReactionOutcome {
        sentMeshcoreReactions += Triple(messageId, emoji, consented)
        return meshcoreReactionOutcome
    }

    /** Commons reactions passed to [sendCommonsReaction], as (conversation, message, emoji), in order. */
    val sentCommonsReactions = mutableListOf<Triple<String, String, String>>()

    override suspend fun sendCommonsReaction(
        conversationId: String,
        messageId: String,
        emoji: String,
    ): Boolean {
        sentCommonsReactions += Triple(conversationId, messageId, emoji)
        return sendCommonsResult
    }

    override suspend fun sendTyping(conversationId: String) {
        sentTyping += conversationId
    }

    /** What [editMessage] answers; refused, as the interface's default, unless a case says otherwise. */
    var editOutcome = EditOutcome.Refused

    /** The ids [editMessage] was asked to edit, in order. */
    val editedIds = mutableListOf<String>()

    override suspend fun editMessage(
        messageId: String,
        text: String,
        mentions: List<Mention>,
        styles: List<StyleSpan>,
        declared: DeclaredLangs,
        draftTranslatedFrom: String?,
    ): EditOutcome {
        editedIds += messageId
        return editOutcome
    }
}
