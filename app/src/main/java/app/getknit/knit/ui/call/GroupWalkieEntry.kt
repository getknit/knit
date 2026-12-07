package app.getknit.knit.ui.call

import android.content.Context
import android.content.Intent
import app.getknit.knit.call.GroupCallLog
import app.getknit.knit.call.GroupCallManager
import app.getknit.knit.call.GroupJoin
import app.getknit.knit.call.LiveGroupCall
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.GroupMembersStore
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.identity.Identity
import app.getknit.knit.mesh.AcceptanceSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What [GroupWalkieEntry.join] came to: the manager's answer, the session's id and the members it sends to. */
class GroupWalkieJoined(
    val join: GroupJoin,
    val session: String?,
    val members: List<String>,
) {
    val joined: Boolean get() = join == GroupJoin.JOINED || join == GroupJoin.ALREADY
}

/**
 * How a phone joins its group's mesh call (ADR 2026-11.ry36): the group chat's Mesh call button, its
 * band's Join and the debug bridge all come here. A group has one call: joining takes the session its members' beacons
 * offer ([GroupCallManager.offers]), or starts one, whose HERE beacons then offer it to the rest.
 *
 * A member this phone blocked, or whose DM it never accepted, is left out: our voice goes only where the receiving side
 * would take theirs (`InboundPipeline.handleGroupTalk`), and one who leaves the group or is blocked mid-session drops out of
 * it, keys and all ([GroupCallManager.setMembers]). A change of the group's roster rekeys. Joining opens the call screen,
 * which asks for nothing more than a 1:1 call's does.
 */
class GroupWalkieEntry(
    private val context: Context,
    private val calls: GroupCallManager,
    private val groups: GroupRepository,
    private val settings: SettingsStore,
    private val peers: PeerRepository,
    private val messages: MessageRepository,
    private val identity: Identity,
    private val scope: CoroutineScope,
    // The LEAVE beacon for a session (`MeshManager.sendGroupCallLeave`), sent by [leaveGroup] before the group is left.
    private val sendLeave: suspend (groupId: String, sid: String, kid: Int) -> Boolean = { _, _, _ -> false },
    // The calls on now with their thread cards (null: no cards, as in a rig).
    private val log: GroupCallLog? = null,
) {
    /**
     * Joins [groupId]'s call — the offered session, or a new one — or session [session] where the bridge names one; null
     * when this phone is in no such group. [open] brings the call screen up on a join (Knit must be in the foreground to
     * start it).
     */
    suspend fun join(
        groupId: String,
        session: String? = null,
        open: Boolean = true,
    ): GroupWalkieJoined? {
        val group = groups.find(groupId)?.takeIf { !it.left } ?: return null
        val me = identity.nodeId()
        val members = eligible(group, me, settings.blockedNodeIds.first(), accepted = AcceptanceSnapshot.of(settings, peers, messages, me))
        val roster = rosterOf(group, me)
        val (join, sid) =
            if (session != null) {
                calls.join(session, groupId, members, roster).let { it to session }
            } else {
                calls.enter(groupId, members, roster)
            }
        val joined = GroupWalkieJoined(join, sid, members)
        if (join == GroupJoin.JOINED) watchMembers(groupId, me)
        if (joined.joined && open) open()
        return joined
    }

    /** [groupId]'s call while it is on, with its thread card's row ([GroupCallLog.live]); null when none is. */
    fun live(groupId: String): Flow<LiveGroupCall?> = (log?.live ?: NONE).map { it[groupId] }.distinctUntilChanged()

    /** Brings the call screen up on this phone's group session, if it is in one; false when it is not. */
    fun open(): Boolean {
        val id = calls.state.value?.callId ?: return false
        context.startActivity(CallActivity.intent(context, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    /**
     * Leaves this phone's call on [groupId], if it is in one, before this phone leaves the group itself: the LEAVE goes out
     * while the group is still held, since a seal in a group already left is refused.
     */
    suspend fun leaveGroup(groupId: String) {
        val left = calls.leaveGroup(groupId) ?: return
        val _ = runCatching { sendLeave(left.groupId, left.sid, left.kid) }
    }

    // While this join lasts, the group's roster, the block list and who is accepted as they move: a member gone from any is
    // dropped, and a change of the roster itself rekeys. Settled a moment, so a burst of changes mints one key.
    @OptIn(FlowPreview::class) // debounce
    private fun watchMembers(
        groupId: String,
        me: String,
    ) {
        val callId = calls.state.value?.callId ?: return
        val watch =
            scope.launch {
                combine(groups.observeGroup(groupId), groups.observeRosterClock(groupId), settings.blockedNodeIds, ::Triple)
                    .debounce(MEMBERS_SETTLE_MS)
                    .collect { (group, clock, blocked) ->
                        val held = group?.takeIf { !it.left }
                        if (held == null) {
                            calls.setMembers(emptyList(), emptySet(), clock)
                            return@collect
                        }
                        val accepted = AcceptanceSnapshot.of(settings, peers, messages, me)
                        // The clock too: a leave and a rejoin settled into one emission leave the roster as it was, yet
                        // the leave retired the group's chains under the HERE the rejoiner would have to open.
                        calls.setMembers(eligible(held, me, blocked, accepted), rosterOf(held, me), clock)
                    }
            }
        scope.launch {
            calls.state.distinctUntilChanged { a, b -> a?.callId == b?.callId }.first { it?.callId != callId }
            watch.cancel()
        }
    }

    // [group]'s members this phone's voice goes to: in the roster, not departed, not us, not blocked, accepted.
    private suspend fun eligible(
        group: GroupEntity,
        me: String,
        blocked: Set<String>,
        accepted: AcceptanceSnapshot,
    ): List<String> = rosterOf(group, me).filter { it !in blocked && accepted.isAccepted(it) }

    // [group]'s roster less departed members and us: what a change of rekeys.
    private fun rosterOf(
        group: GroupEntity,
        me: String,
    ): Set<String> {
        val departed = GroupMembersStore.decode(group.departed).toSet()
        return GroupMembersStore.decode(group.members).filterTo(LinkedHashSet()) { it != me && it !in departed }
    }

    private companion object {
        // How long the roster and block list must hold still before the session takes them: a few departures at once
        // mint one key (the crypto design pass of 2026-11-26).
        const val MEMBERS_SETTLE_MS = 2_000L
    }
}

private val NONE = kotlinx.coroutines.flow.MutableStateFlow<Map<String, LiveGroupCall>>(emptyMap())
