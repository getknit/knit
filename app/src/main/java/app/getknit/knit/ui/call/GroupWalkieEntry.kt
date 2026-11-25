package app.getknit.knit.ui.call

import android.content.Context
import android.content.Intent
import app.getknit.knit.call.GroupCallManager
import app.getknit.knit.call.GroupJoin
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.identity.Identity
import app.getknit.knit.mesh.AcceptanceSnapshot
import kotlinx.coroutines.flow.first

/** What [GroupWalkieEntry.join] came to: the manager's answer, the session's id and the members it sends to. */
class GroupWalkieJoined(
    val join: GroupJoin,
    val session: String,
    val members: List<String>,
) {
    val joined: Boolean get() = join == GroupJoin.JOINED || join == GroupJoin.ALREADY
}

/**
 * How a phone joins its group's walkie (the group mesh call's Phase 1, debug builds only): the group chat's Mesh call
 * button and the debug bridge both come here. Nothing announces a session on the wire in this phase, so each group has
 * one channel ([channelOf]) every member joins by the same id, and a member who taps later hears the rest.
 *
 * A member this phone blocked, or whose DM it never accepted, is left out: our voice goes only where the receiving side
 * would take theirs (`InboundPipeline.handleTalk`). Joining opens the call screen, which asks for nothing more than a
 * 1:1 call's does.
 */
class GroupWalkieEntry(
    private val context: Context,
    private val calls: GroupCallManager,
    private val groups: GroupRepository,
    private val settings: SettingsStore,
    private val peers: PeerRepository,
    private val messages: MessageRepository,
    private val identity: Identity,
) {
    /**
     * Joins [groupId]'s channel, or session [session] where the bridge names another; null when this phone is in no
     * such group. [open] brings the call screen up on a join (Knit must be in the foreground to start it).
     */
    suspend fun join(
        groupId: String,
        session: String = channelOf(groupId),
        open: Boolean = true,
    ): GroupWalkieJoined? {
        val group = groups.find(groupId)?.takeIf { !it.left } ?: return null
        val me = identity.nodeId()
        val blocked = settings.blockedNodeIds.first()
        val accepted = AcceptanceSnapshot.of(settings, peers, messages, me)
        val members = GroupMembersStore.decode(group.members).filter { it != me && it !in blocked && accepted.isAccepted(it) }
        val joined = GroupWalkieJoined(calls.join(session, groupId, members), session, members)
        if (joined.joined && open) {
            context.startActivity(CallActivity.intent(context, session).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        return joined
    }

    companion object {
        /** The one walkie channel of group [groupId] in this phase: the same id on every member's phone. */
        fun channelOf(groupId: String): String = "gw-$groupId"
    }
}
