package app.getknit.knit.ui.call

import android.content.Context
import android.graphics.Bitmap
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import app.getknit.knit.R
import app.getknit.knit.call.CallState
import app.getknit.knit.data.BlobRepository
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.data.message.ConversationKind
import app.getknit.knit.data.message.groupTitle
import app.getknit.knit.identity.Identity
import app.getknit.knit.notifications.NotificationAvatars
import app.getknit.knit.ui.theme.ThemePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Who a call notification is with: the peer's label and the face the chat list draws for them. */
internal class CallFace(
    val name: String,
    bitmap: Bitmap,
) {
    // Adaptive, as the message notifications' people are: the system masks it to its own avatar shape.
    val icon: IconCompat = IconCompat.createWithAdaptiveBitmap(bitmap)

    val person: Person
        get() =
            Person
                .Builder()
                .setName(name)
                .setIcon(icon)
                .setImportant(true)
                .build()
}

/**
 * The faces the call notifications show (experimental, `CALLS_WIRED`): the peer's avatar photo when one is held, else
 * their initial on their own tint, both painted by the message notifications' [NotificationAvatars] so a caller looks
 * the same in a call as in a thread (ADR 2026-09.j8c7). The repositories are late-bound, like [CallController]'s, so
 * building this at process start opens no database.
 */
internal class CallFaces(
    private val context: Context,
    private val peers: () -> PeerRepository,
    private val blobs: () -> BlobRepository,
    private val theme: () -> ThemePreferences,
    // A group walkie session's group and this phone's own id, for the group's title (null: no group walkie wired).
    private val groups: (() -> GroupRepository)? = null,
    private val identity: () -> Identity? = { null },
) {
    private val avatars by lazy { NotificationAvatars(context, theme()) }

    suspend fun of(peerId: String): CallFace {
        val repository = peers()
        val peer = repository.find(peerId)
        val name = repository.labelIndex().labelFor(peerId, peer?.name).text
        // The user's photo for them first, as every surface here draws it (ADR 2026-12.zffz).
        val bytes = repository.faceBytes(peerId) { blobs().bytes(it) }
        // A peer's photo is decoded bounded, but still decoded: never on the service's main-thread collector.
        val bitmap = withContext(Dispatchers.Default) { avatars.bitmapFor(bytes) ?: avatars.letterAvatar(name, key = peerId) }
        return CallFace(name, bitmap)
    }

    /** [state]'s face: its group's photo and title for a group walkie session, else the peer's ([of]). */
    suspend fun ofCall(state: CallState): CallFace {
        val groupId = state.group ?: return of(state.peerId)
        val repository = groups?.invoke() ?: return of(state.peerId)
        val name = groupCallTitle(context, peers(), repository, groupId, identity()?.nodeId())
        val bytes = repository.find(groupId)?.photoShownHash?.let { blobs().bytes(it) }
        val bitmap =
            withContext(Dispatchers.Default) {
                avatars.bitmapFor(bytes) ?: avatars.fallbackAvatar(ConversationKind.GROUP, name, key = groupId, faces = emptyList())
            }
        return CallFace(name, bitmap)
    }
}

/** A group call's title as the chat list draws the group: its stored name, else its other members' labels. */
internal suspend fun groupCallTitle(
    context: Context,
    peers: PeerRepository,
    groups: GroupRepository,
    groupId: String,
    me: String?,
): String {
    val unnamed = context.getString(R.string.group_unnamed)
    val group = groups.find(groupId) ?: return unnamed
    val labels = peers.labelIndex()
    return groupTitle(labels.shownGroup(group.name), GroupMembersStore.decode(group.members), me, fallback = unnamed) {
        labels.labelFor(it).text
    }
}
