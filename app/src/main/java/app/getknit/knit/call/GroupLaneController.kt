package app.getknit.knit.call

import android.util.Log
import app.getknit.knit.mesh.GroupLanePort
import app.getknit.knit.mesh.everyRound
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.runRound
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.random.Random

/** What the lane controller needs from the mesh and the radio (wired in `CallWiring`; faked in tests). */
interface GroupLaneMesh {
    /** Whether this phone may raise a group now: the hosting guard allows it and nobody holds the radio. */
    fun canHost(): Boolean

    /** Whether this phone may join a group now: nobody holds the radio. */
    fun canJoin(): Boolean

    /** Seals and sends the invite [ticket] for session [sid] of [groupId] under this phone's talk key, over the radios. */
    suspend fun sendInvite(
        groupId: String,
        sid: String,
        ticket: GroupLaneTicket,
    )

    /** The host's check of a member's call frame ([GroupLaneHooks.check]). */
    suspend fun check(wire: WireEnvelope): String?

    /** A call frame off the lane to this phone's router ([GroupLaneHooks.deliver]). */
    suspend fun deliver(
        wire: WireEnvelope,
        hostId: String,
    )
}

/** This phone's own fitness to bridge: its call audio on a Bluetooth headset, charging, battery low. */
data class LaneFitness(
    val sco: Boolean = false,
    val charging: Boolean = false,
    val batteryLow: Boolean = false,
)

/**
 * Where the mesh sends this phone's call frames, as the controller decides it (ADR 2026-12.fc65): [up] while a lane
 * carries them, [bridging] while this phone bridges members off it, [onLane] the lane's roster, [hostId] its host.
 */
data class GroupLaneRoute(
    val up: Boolean = false,
    val bridging: Boolean = false,
    val onLane: Set<String> = emptySet(),
    val hostId: String? = null,
)

data class GroupLaneControllerTimings(
    /** How long a member that holds another's key waits for an invite before it raises a group itself, plus jitter. */
    val hostWaitMs: Long = 4_000,
    val hostJitterMs: Long = 2_000,
    val tickMs: Long = 1_000,
    /** The floor between two invites sent to answer one off-lane member's HERE. */
    val inviteFloorMs: Long = 5_000,
    /** A lane member's frames missing this long while the roster says it is on the lane: the host is dropping them. */
    val livenessMs: Long = 45_000,
    /** How long a member counts as heard directly over Bluetooth after its last verified copy. */
    val heardMs: Long = 45_000,
    /** Failed joins in one session before this phone stops trying and stays bridged. */
    val joinFailures: Int = 3,
    /** How soon a failed join is tried again under the last invite (a radio still busy handing over). */
    val joinRetryMs: Long = 3_000,
    /** Once any invite was seen in the session, how long none must come before this phone raises a group itself. */
    val inviteSilenceMs: Long = 45_000,
)

/**
 * Runs a group call's Wi-Fi Direct lane for the session this phone is in (ADR 2026-12.fc65): who hosts, who joins whose
 * group, what moves a member between groups, and what sends it back to the radios. Every input is an event on one loop,
 * so its state is never touched from two threads. Lanes are raised through [laneOf], one per raise or join, under an
 * owner unique to it.
 *
 * - **Hosting.** The phone that started the session hosts at once if it can. Any other that can and has held another
 *   member's key for [GroupLaneControllerTimings.hostWaitMs] (plus jitter) with no invite heard raises one.
 * - **Invites.** A host sends its invite once the group is up, after each of its HEREs ([onHereSent]), and to answer a HERE
 *   from a session member not on its lane ([onHereHeard]), floored per member.
 * - **Glare.** A lane with members is kept. Between groups raised at once, the smaller host node id wins.
 * - **Succession.** When a member's lane ends, the member with the smallest node id on the last roster raises the next.
 * - **Give-up.** [GroupLaneControllerTimings.joinFailures] failed joins in a session, and this phone stays bridged.
 * - **Liveness.** A roster member none of whose frames came over the lane for [GroupLaneControllerTimings.livenessMs]:
 *   the host is dropping them, so this phone leaves it and never takes its invites again in the session.
 */
@Suppress("TooManyFunctions")
class GroupLaneController(
    private val self: suspend () -> String,
    private val laneOf: (owner: String, selfId: String, hooks: GroupLaneHooks) -> GroupLaneHandle,
    private val mesh: GroupLaneMesh,
    private val fitness: () -> LaneFitness,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timings: GroupLaneControllerTimings = GroupLaneControllerTimings(),
    private val jitter: () -> Long = { Random.nextLong(timings.hostJitterMs + 1) },
) : GroupLanePort {
    private sealed interface Event {
        class Session(
            val state: GroupCallState?,
        ) : Event

        class Invite(
            val sender: String,
            val groupId: String,
            val sid: String,
            val ticket: GroupLaneTicket,
        ) : Event

        data object HereSent : Event

        class HereHeard(
            val sender: String,
        ) : Event

        class Roster(
            val roster: GroupLaneFrame.Roster,
        ) : Event

        class LaneMoved(
            val lane: GroupLaneHandle,
            val state: GroupLaneState,
        ) : Event

        class TicketUp(
            val lane: GroupLaneHandle,
            val ticket: GroupLaneTicket?,
        ) : Event

        data object Tick : Event

        class Off(
            val off: Boolean,
        ) : Event
    }

    private val events = Channel<Event>(Channel.UNLIMITED)
    private val routeNow = MutableStateFlow(GroupLaneRoute())

    /** Where the mesh sends this phone's call frames now. */
    val route: StateFlow<GroupLaneRoute> = routeNow.asStateFlow()

    private val _laneState = MutableStateFlow<GroupLaneState?>(null)

    /** The current lane's state, for the debug bridge; null with none. */
    val laneState: StateFlow<GroupLaneState?> = _laneState.asStateFlow()

    // ---- loop state: touched only on the loop ----
    private var session: GroupCallState? = null
    private var lane: GroupLaneHandle? = null
    private var laneHost: String? = null
    private var ticket: GroupLaneTicket? = null
    private var raises = 0
    private var joinFailures = 0
    private var gaveUp = false
    private val badHosts = HashSet<String>()
    private var keyHeldAt: Long? = null
    private var waitUntil: Long? = null
    private var inviteSeenAt: Long? = null

    // The last invite taken, a copy of its own (a lane zeroes the one it joined under): a failed join tries it again.
    private class LastInvite(
        val host: String,
        val ticket: GroupLaneTicket,
        val at: Long,
    )

    private var lastInvite: LastInvite? = null
    private var retryJoinAt: Long? = null
    private var roster: GroupLaneFrame.Roster? = null
    private val invitedAt = HashMap<String, Long>()
    private var laneSince = 0L
    private var laneReached = false
    private var laneWatchers: List<Job> = emptyList()
    private var off = false

    // ---- touched from any thread ----
    private val heard = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val laneFrom = java.util.concurrent.ConcurrentHashMap<String, Long>()

    @Volatile private var members: Set<String> = emptySet()

    // The session's members as the call layer admits them (roster less departed, blocked and unaccepted), this phone too:
    // whose radio copy behind a cast the lane may take ([admits], ADR 2026-12.f92p).
    @Volatile private var sessionRoster: Set<String> = emptySet()

    @Volatile private var currentLane: GroupLaneHandle? = null

    // This phone's node id, read once as the loop starts.
    private var selfId = ""

    /** The current lane's state with its counters read now, for the debug bridge; null with none. */
    fun laneSnapshot(): GroupLaneState? = currentLane?.snapshot()

    /** Starts the loop, following [calls] (the joined session). */
    fun start(calls: StateFlow<GroupCallState?>) {
        scope.launch {
            selfId = self()
            launch { calls.collect { events.send(Event.Session(it)) } }
            // One event's failure costs that event, never the loop (#206).
            for (e in events) {
                runRound(
                    { Log.w(TAG, "group lane: ${e.javaClass.simpleName} failed: ${it.javaClass.simpleName}") },
                ) { handle(e) }
            }
        }
        scope.everyRound(timings.tickMs, { Log.w(TAG, "group lane tick failed: ${it.javaClass.simpleName}") }) {
            events.send(Event.Tick)
        }
    }

    /** An invite opened from [sender] for session [sid] of [groupId] (the pipeline's checks passed). */
    fun onInvite(
        sender: String,
        groupId: String,
        sid: String,
        ticket: GroupLaneTicket,
    ) {
        events.trySend(Event.Invite(sender, groupId, sid, ticket))
    }

    /** Debug builds (a bridge trial): [off] keeps this phone off any lane, as a phone that cannot join would be. */
    fun setOff(off: Boolean) {
        events.trySend(Event.Off(off))
    }

    /** This phone just sent its HERE: a host's invite follows it. */
    fun onHereSent() {
        events.trySend(Event.HereSent)
    }

    /** A HERE from [sender] reached this phone over a radio. */
    override fun onHereHeard(sender: String) {
        events.trySend(Event.HereHeard(sender))
    }

    /** A verified call frame from [sender] came straight off a radio link of its own: [sender] is heard directly. */
    override fun onHeardDirect(sender: String) {
        heard[sender] = clock()
    }

    /** A call frame from [sender] came over the lane (every copy, before the dedup): for the liveness check. */
    override fun onLaneFrame(sender: String) {
        laneFrom[sender] = clock()
    }

    /** Sends this phone's call frame [wire] down the lane, if one is up. */
    override fun send(wire: WireEnvelope) {
        currentLane?.takeIf { it.up }?.send(wire)
    }

    override val up: Boolean get() = currentLane?.up == true

    override val bridging: Boolean get() = routeNow.value.bridging

    override val onLane: Set<String> get() = routeNow.value.onLane

    override fun admits(sender: String): Boolean = sender in sessionRoster

    private val hooks =
        object : GroupLaneHooks {
            override suspend fun admits(memberId: String): Boolean = memberId in members

            override fun sessionSize(): Int = members.size

            override fun sessionMembers(): Set<String> = members

            override suspend fun check(wire: WireEnvelope): String? = mesh.check(wire)?.takeIf { it in members }

            override suspend fun deliver(
                wire: WireEnvelope,
                hostId: String,
            ) = mesh.deliver(wire, hostId)

            override fun hears(offLane: Set<String>): GroupLaneFrame.Hears {
                val now = clock()
                val f = ownFitness()
                val direct = heard.filter { (id, at) -> id in offLane && now - at <= timings.heardMs }.keys.sorted()
                return GroupLaneFrame.Hears(direct.take(GroupLaneFrames.MAX_IDS), f.sco, f.charging, f.batteryLow)
            }

            override fun onRoster(roster: GroupLaneFrame.Roster) {
                events.trySend(Event.Roster(roster))
            }
        }

    @Suppress("CyclomaticComplexMethod") // a flat dispatch over the loop's events
    private suspend fun handle(e: Event) {
        when (e) {
            is Event.Session -> {
                onSession(e.state)
            }

            is Event.Invite -> {
                onInviteEvent(e)
            }

            Event.HereSent -> {
                ticket?.let { if (lane?.state?.value?.role == GroupLaneState.Role.HOST) invite(it) }
            }

            is Event.HereHeard -> {
                onHere(e.sender)
            }

            is Event.Roster -> {
                onRoster(e.roster)
            }

            is Event.LaneMoved -> {
                if (e.lane === lane) onLaneMoved(e.state)
            }

            is Event.TicketUp -> {
                if (e.lane === lane) onTicket(e.ticket)
            }

            Event.Tick -> {
                onTick()
            }

            is Event.Off -> {
                off = e.off
                if (off) stopLane()
            }
        }
    }

    @Suppress("CyclomaticComplexMethod") // a new session resets every per-session fact, in one place
    private suspend fun onSession(s: GroupCallState?) {
        val before = session
        session = s
        members = s?.let { it.inCall + selfId }.orEmpty()
        sessionRoster = s?.let { it.members.toSet() + selfId }.orEmpty()
        if (s == null || before == null || s.id != before.id) {
            stopLane()
            joinFailures = 0
            gaveUp = false
            badHosts.clear()
            keyHeldAt = null
            waitUntil = null
            inviteSeenAt = null
            forgetInvite()
            invitedAt.clear()
            if (s != null && s.startedHere && mayHost()) host(s)
        } else if (lane?.state?.value?.role == GroupLaneState.Role.HOST) {
            // A member that left the session (or was blocked) is dropped from the lane: admission is not checked once only.
            lane?.prune(members)
            if (s.kid != before.kid) lane?.rotate(s.kid)
        }
        if (s != null && keyHeldAt == null && (s.inCall - selfId).isNotEmpty()) {
            keyHeldAt = clock()
            waitUntil = clock() + timings.hostWaitMs + jitter()
        }
    }

    @Suppress("CyclomaticComplexMethod") // one invite against each role this phone can be in, in one place
    private suspend fun onInviteEvent(e: Event.Invite) {
        val s = session
        if (s == null || !takes(e, s)) {
            e.ticket.secret.fill(0)
            return
        }
        inviteSeenAt = clock()
        remember(e)
        val current = lane
        val state = current?.state?.value
        when {
            state?.role == GroupLaneState.Role.HOST -> {
                // A lane with members is kept; between groups raised at once, the smaller host id wins.
                if (state.members.size > 1 || e.sender > selfId) return
                stopLane()
                join(s, e.sender, e.ticket)
            }

            state?.role == GroupLaneState.Role.MEMBER && laneHost == e.sender -> {
                val held = ticket
                if (held != null && held.credentials.ssid == e.ticket.credentials.ssid) {
                    if (held.kid != e.ticket.kid) {
                        ticket = e.ticket
                        current.reconnect(e.ticket)
                    }
                } else {
                    stopLane()
                    join(s, e.sender, e.ticket)
                }
            }

            state?.role == GroupLaneState.Role.MEMBER -> {
                // Another host while ours holds: kept. While ours is down, the newcomer's.
                if (current.up) return
                stopLane()
                join(s, e.sender, e.ticket)
            }

            else -> {
                if (!gaveUp && mesh.canJoin()) join(s, e.sender, e.ticket)
            }
        }
    }

    private suspend fun onHere(sender: String) {
        val s = session ?: return
        val t = ticket ?: return
        if (lane?.state?.value?.role != GroupLaneState.Role.HOST || sender !in s.inCall) return
        if (sender in
            lane
                ?.state
                ?.value
                ?.members
                .orEmpty()
        ) {
            return
        }
        val now = clock()
        if (now - (invitedAt[sender] ?: Long.MIN_VALUE / 2) < timings.inviteFloorMs) return
        invitedAt[sender] = now
        invite(t)
    }

    private fun onRoster(r: GroupLaneFrame.Roster) {
        roster = r
        publishRoute()
    }

    private suspend fun onLaneMoved(state: GroupLaneState) {
        _laneState.value = state
        publishRoute()
        if (state.stage != "failed" && state.stage != "ended") {
            if ((state.stage == "lane" || state.stage == "hosting") && !laneReached) {
                laneReached = true
                laneSince = clock()
            }
            return
        }
        val wasMember = state.role == GroupLaneState.Role.MEMBER
        val reached = laneReached
        val lastRoster = roster
        val oldHost = laneHost
        stopLane()
        val s = session ?: return
        if (wasMember && !reached) {
            joinFailures += 1
            if (joinFailures >= timings.joinFailures) gaveUp = true else retryJoinAt = clock() + timings.joinRetryMs
            return
        }
        // Succession: the smallest id on the last roster, the old host aside, raises the next group.
        val next = lastRoster?.members?.filter { it != oldHost }?.minOrNull()
        if (wasMember && next == selfId && mayHost()) host(s)
    }

    private suspend fun onTicket(t: GroupLaneTicket?) {
        val s = session ?: return
        if (t == null) return
        val first = ticket == null || ticket?.kid != t.kid
        ticket = t
        if (first) invite(t)
        if (s.kid != t.kid) lane?.rotate(s.kid)
    }

    @Suppress("CyclomaticComplexMethod") // hosting when nobody invited, and the liveness check
    private suspend fun onTick() {
        val s = session ?: return
        val now = clock()
        val current = lane
        if (current == null) {
            val retry = lastInvite?.takeIf { retryDue(now, it) }
            when {
                retry != null -> {
                    retryJoinAt = null
                    join(s, retry.host, retry.ticket.copy())
                }

                waitedForInvite(now) && mayHost() -> {
                    host(s)
                }
            }
            return
        }
        // Liveness: a roster member none of whose frames came over the lane for too long.
        val r = roster ?: return
        if (current.state.value.role != GroupLaneState.Role.MEMBER || !laneReached || now - laneSince < timings.livenessMs) return
        val silent = r.members.filter { it != selfId && it != laneHost && now - (laneFrom[it] ?: 0L) > timings.livenessMs }
        if (silent.isNotEmpty()) {
            laneHost?.let { badHosts += it }
            stopLane()
        }
    }

    private fun ownFitness(): LaneFitness = fitness()

    // Whether this phone may raise a group now: not kept off a lane, and the radio and the hosting guard allow it.
    private fun mayHost(): Boolean = !off && mesh.canHost()

    // Whether a member that never heard an invite has waited long enough to raise a group itself.
    private fun waitedForInvite(now: Long): Boolean {
        val wait = waitUntil ?: return false
        val seen = inviteSeenAt
        // Before any invite, the short wait; after one, a host exists somewhere: only its silence raises a group here.
        val quiet = if (seen == null) true else now - seen >= timings.inviteSilenceMs
        return !gaveUp && now >= wait && quiet
    }

    // Whether a failed join is due to be tried again under [last]: still fresh, the radio free, and not given up.
    private fun retryDue(
        now: Long,
        last: LastInvite,
    ): Boolean {
        val at = retryJoinAt ?: return false
        return !off && !gaveUp && now >= at && now - last.at < GroupCallManager.FRESH_MS && mesh.canJoin()
    }

    private fun remember(e: Event.Invite) {
        lastInvite?.ticket?.secret?.fill(0)
        lastInvite = LastInvite(e.sender, e.ticket.copy(), clock())
    }

    private fun forgetInvite() {
        lastInvite?.ticket?.secret?.fill(0)
        lastInvite = null
        retryJoinAt = null
    }

    // Whether [e] is an invite this phone may act on: for its session, from another member it has not caught dropping.
    private fun takes(
        e: Event.Invite,
        s: GroupCallState,
    ): Boolean = !off && e.sid == s.id && e.groupId == s.groupId && e.sender != selfId && e.sender !in badHosts

    private fun host(s: GroupCallState) {
        val l = newLane()
        laneHost = selfId
        l.host(s.id, s.kid)
    }

    private fun join(
        s: GroupCallState,
        hostId: String,
        t: GroupLaneTicket,
    ) {
        val l = newLane()
        laneHost = hostId
        ticket = t
        l.join(t, s.id, hostId)
    }

    private fun newLane(): GroupLaneHandle {
        raises += 1
        val l = laneOf("gcall:${session?.id}:$raises", selfId, hooks)
        lane = l
        currentLane = l
        laneSince = 0L
        laneReached = false
        // Followed until the lane is stopped, so a stopped lane is never kept alive by its collectors.
        laneWatchers =
            listOf(
                scope.launch { l.state.collect { events.send(Event.LaneMoved(l, it)) } },
                scope.launch { l.invite.collect { events.send(Event.TicketUp(l, it)) } },
            )
        return l
    }

    private suspend fun stopLane() {
        val l = lane ?: return
        laneWatchers.forEach { it.cancel() }
        laneWatchers = emptyList()
        lane = null
        currentLane = null
        laneHost = null
        ticket?.secret?.fill(0)
        ticket = null
        roster = null
        laneSince = 0L
        laneReached = false
        laneFrom.clear()
        l.stop()
        _laneState.value = null
        publishRoute()
    }

    private suspend fun invite(t: GroupLaneTicket) {
        val s = session ?: return
        mesh.sendInvite(s.groupId, s.id, t)
    }

    private fun publishRoute() {
        val l = lane
        val r = roster
        routeNow.value =
            GroupLaneRoute(
                up = l?.up == true,
                bridging = r != null && selfId in r.bridges,
                onLane = r?.members?.toSet().orEmpty(),
                hostId = laneHost,
            )
    }
}

private const val TAG = "KnitCall"
