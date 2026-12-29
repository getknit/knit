package app.getknit.knit.ui.group

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.getknit.knit.R
import app.getknit.knit.TextLimits
import app.getknit.knit.clampToUtf16
import app.getknit.knit.data.AvatarStore
import app.getknit.knit.data.BlobRepository
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.draft.DraftRepository
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.data.group.toGroupInfo
import app.getknit.knit.data.message.GroupFace
import app.getknit.knit.data.message.groupFaces
import app.getknit.knit.data.message.groupTitle
import app.getknit.knit.data.settings.ChatMutes
import app.getknit.knit.identity.Identity
import app.getknit.knit.mesh.MeshController
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.normalizeSingleLine
import app.getknit.knit.notifications.ChatMuteHandle
import app.getknit.knit.notifications.MuteFor
import app.getknit.knit.ui.call.GroupWalkieEntry
import app.getknit.knit.ui.util.computeAvatarCrop
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One member row on the group-details screen, resolved to a display name + avatar + live presence. */
data class GroupMemberRow(
    val nodeId: String,
    val displayName: String,
    val avatarHash: String?,
    val online: Boolean,
    val isSelf: Boolean,
    // The ` (Alias)` suffix already inside [displayName] when another known peer shares the name (ADR 058).
    val discriminator: String? = null,
)

/** The group as shown on the details/settings screen: name, photo, and the resolved member roster. */
data class GroupDetailsUiState(
    val groupId: String,
    val title: String,
    val photoHash: String?,
    val members: List<GroupMemberRow>,
    // The header avatar's cluster when there is no photo: the roster minus us, by node id (`groupFaces`,
    // ADR 2026-09.zapp) — not [members]' self-first, online-first order, which is the list's, not the disc's.
    val faces: List<GroupFace> = emptyList(),
    // Display names of members whose pinned profile can't yet do the group ratchet (missing
    // capability or prekey) — they pin the whole group's traffic at v1. Empty = forward secrecy active.
    // Mirrors MeshManager.groupRatchetEligible's per-member conditions against the same peers table.
    val fsBlockers: List<String> = emptyList(),
    // False once the group is left/deleted (its row is gone), so the screen can fall back to closing.
    val exists: Boolean = true,
)

/**
 * Backs the group details / settings screen (keyed by [groupId]). It surfaces the group's title
 * (shared name, or a locally-derived one via [groupTitle]), its photo, and the member roster resolved
 * against the cached peer profiles + live presence (the smoothed reachable set exposed as
 * [MeshManager.neighbors]). It also owns the group-management actions — rename, set photo, leave —
 * relocated here from the chat header so this screen is the single group-settings surface. The mesh
 * side of each action mirrors [app.getknit.knit.ui.chat.ChatViewModel]'s send path
 * ([GroupEntity.toInfo] floods the self-describing [GroupInfo] so members converge last-writer-wins).
 */
class GroupDetailsViewModel(
    private val groupId: String,
    private val groups: GroupRepository,
    private val drafts: DraftRepository,
    peers: PeerRepository,
    private val meshManager: MeshController,
    private val avatars: AvatarStore,
    private val blobs: BlobRepository,
    identity: Identity,
    context: Context,
    // The chats the user muted (ADR 2026-11.sp7k): null in a rig that wires none, which offers no Mute.
    private val mutes: ChatMutes? = null,
    // The group's mesh call, where the group walkie is wired (ADR 2026-11.ry36): left before the group, so its LEAVE is
    // sealed while the group is still held. Null in every other build.
    private val groupWalkie: GroupWalkieEntry? = null,
) : ViewModel() {
    private val me = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch { me.value = identity.nodeId() }
    }

    val state: StateFlow<GroupDetailsUiState> =
        combine(
            groups.observeGroup(groupId),
            peers.observeDirectory(),
            meshManager.neighbors,
            me,
        ) { group, directory, neighbors, myId ->
            val members = group?.let { GroupMembersStore.decode(it.members) }.orEmpty()
            val peersByNode = directory.byNode
            val onlineIds = neighbors.map { it.nodeId }.toSet()
            val rows =
                members.map { id ->
                    val label = directory.label(id)
                    GroupMemberRow(
                        nodeId = id,
                        displayName = label.text,
                        avatarHash = directory.faceHash(id),
                        online = id in onlineIds,
                        isSelf = id == myId,
                        discriminator = label.discriminator,
                    )
                }
            val fsBlockers =
                members
                    .filter { it != myId }
                    .filter { id ->
                        val peer = peersByNode[id]
                        peer?.pubKey == null ||
                            (peer.capabilities ?: 0L) and Protocol.CAP_RATCHET == 0L ||
                            peer.prekeyId == null ||
                            peer.prekeyPub == null
                    }.map { id -> directory.label(id).text }
            // Self first (rendered as "You"), then the others connected-first, then alphabetical — mirroring
            // the contact picker's ordering.
            val self = rows.firstOrNull { it.isSelf }
            val others =
                rows
                    .filter { !it.isSelf }
                    .sortedWith(compareByDescending<GroupMemberRow> { it.online }.thenBy { it.displayName.lowercase() })
            GroupDetailsUiState(
                groupId = groupId,
                fsBlockers = fsBlockers,
                title =
                    groupTitle(
                        storedName = directory.shownGroup(group?.name.orEmpty()),
                        memberIds = members,
                        selfId = myId,
                        fallback = context.getString(R.string.group_unnamed),
                    ) { id -> directory.label(id).text },
                photoHash = group?.photoShownHash,
                members = listOfNotNull(self) + others,
                faces = groupFaces(members, myId, directory),
                exists = group != null,
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            GroupDetailsUiState(groupId = groupId, title = "", photoHash = null, members = emptyList()),
        )

    /**
     * Renames this group: updates the local store immediately and floods a group-update frame so members
     * converge right away (no waiting for the next message). The name is last-writer-wins by timestamp.
     */
    fun renameGroup(newName: String) {
        val trimmed = normalizeSingleLine(newName).clampToUtf16(TextLimits.GROUP_NAME)
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            val group = groups.find(groupId) ?: return@launch
            val updated = group.copy(name = trimmed, nameUpdatedAt = System.currentTimeMillis())
            groups.upsert(updated)
            meshManager.sendGroupUpdate(updated.toGroupInfo())
        }
    }

    // The picked group photo awaiting crop (held here, not in SavedStateHandle — a Bitmap is large and not
    // parcel-friendly — so the crop survives configuration changes). Mirrors ProfileViewModel's avatar crop.
    private val _groupPhotoCropTarget = MutableStateFlow<Bitmap?>(null)
    val groupPhotoCropTarget: StateFlow<Bitmap?> = _groupPhotoCropTarget.asStateFlow()

    /** Picks an image for this group's photo and shows the crop UI; the save happens in [confirmGroupPhoto]. */
    fun pickGroupPhoto(uri: Uri) {
        viewModelScope.launch { _groupPhotoCropTarget.value = avatars.loadForCrop(uri) }
    }

    /**
     * Persists the cropped group photo and floods a group-update frame carrying its hash + clock, so every
     * member converges last-writer-wins and pulls the bytes. Any member can set it; the local row's photo
     * is updated immediately (the bytes are local), so it shows right away. [scale]/[offset]/[diameter]
     * come from the crop dialog's transform — the same flow as the profile avatar.
     */
    fun confirmGroupPhoto(
        scale: Float,
        offset: Offset,
        diameter: Float,
    ) {
        val source = _groupPhotoCropTarget.value ?: return
        _groupPhotoCropTarget.value = null
        viewModelScope.launch {
            val group = groups.find(groupId) ?: return@launch
            val crop = computeAvatarCrop(source.width, source.height, diameter, scale, offset.x, offset.y)
            // Screened before it is stored (ADR 2026-10.9rh6): a refused picture changes nothing and sends nothing.
            val newHash =
                avatars.saveOwnAvatar(source, crop) ?: run {
                    _photoRefused.emit(Unit)
                    return@launch
                }
            // Decided and shown at once: the bytes are already local (ADR 2026-09.nxcq).
            val updated =
                group.copy(photoHash = newHash, photoUpdatedAt = System.currentTimeMillis(), photoShownHash = newHash)
            groups.upsert(updated)
            meshManager.sendGroupUpdate(updated.toGroupInfo())
            listOfNotNull(group.photoHash, group.photoShownHash)
                .distinct()
                .filter { it != newHash }
                .forEach { blobs.deleteIfUnreferenced(it) }
        }
    }

    fun cancelGroupPhotoCrop() {
        _groupPhotoCropTarget.value = null
    }

    /** Emitted when the screen refused a group photo the user picked, so the screen can say why nothing changed. */
    private val _photoRefused = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val photoRefused: SharedFlow<Unit> = _photoRefused.asSharedFlow()

    /** Emitted after the leave persists, so the screen can navigate away (the thread no longer exists). */
    private val _left = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val left: SharedFlow<Unit> = _left.asSharedFlow()

    /**
     * Leaves this group: tells the other members (we're still a member, our key is known), then tombstones
     * it (so its frames stop being delivered and it can't be resurrected) and deletes its messages.
     * Emitted on [left] only after the leave persists, so navigating away can't cancel the write.
     */
    fun leaveGroup() {
        viewModelScope.launch {
            // Whole or not at all: a screen closed mid-leave (the relay push waits a few seconds) must not leave the group
            // told but kept here, with its thread, draft and mute.
            withContext(NonCancellable) {
                groupWalkie?.leaveGroup(groupId)
                meshManager.leaveGroup(groupId)
                // Leaving deletes the thread's messages, and an unsent line in it is no different; a mute of a group
                // this phone is no longer in goes with it.
                drafts.clear(groupId)
                mutes?.unmute(groupId)
            }
            _left.tryEmit(Unit)
        }
    }

    // This chat's mute (ADR 2026-11.sp7k), null in a rig that wires none.
    private val muteHandle = mutes?.let { ChatMuteHandle(it, groupId, viewModelScope) }

    /** Whether the screen offers Mute at all: false in a rig that wires no mutes. */
    val canMute: Boolean = muteHandle != null

    /** When the group's mute ends, null while it is not muted ([ChatMuteHandle.mutedUntil]). */
    val mutedUntil: StateFlow<Long?> = muteHandle?.mutedUntil ?: MutableStateFlow(null)

    fun mute(span: MuteFor) {
        muteHandle?.mute(span)
    }

    fun unmute() {
        muteHandle?.unmute()
    }

    override fun onCleared() {
        _groupPhotoCropTarget.value = null // drop the (large) pending crop bitmap
    }
}
