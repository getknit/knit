package app.getknit.knit.call

import app.getknit.knit.mesh.protocol.FrameId
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom

/**
 * The group walkie session this phone is in (the group mesh call, ADR 2026-11.ry36):
 * session [id] on group [groupId], heard by the group's other [members] — its roster less departed, blocked and
 * unaccepted members, as `GroupWalkieEntry` hands them. Each of their chunks is tagged [tag] like a 1:1 session's
 * ([TalkWire.tagOf]), and [heard] is when each member's last chunk came, on this phone's clock, to within
 * [GroupCallManager.HEARD_STEP_MS]. [inCall] are the members whose live HERE beacon names [id]; [spoke] those a
 * chunk of whose this session admitted within [GroupCallManager.OFFER_MS] and whose newest beacon is neither a LEAVE nor
 * another session's. Wherever members are listed (the call screen's strip, the thread's card) [connected] is drawn,
 * both together: a member on a fading uplink whose HEREs lapse while her bursts still play is in the call (the field run
 * of 2026-12-04). Casts and the lane go by [inCall] alone.
 *
 * [callId] is this join's own id, minted here and kept across a glare switch, which moves [id]: what the call surfaces
 * draw, never an id a peer chose (the thread's card has its own, `GroupCallEpisodes`). [kid] names this phone's talk key now (a rekey or
 * a switch mints another, and the beacon loop follows it). [muted] holds the hands-free microphone shut, as a call's Mute
 * does; [endedAt] is when this phone left it, on [GroupCallManager.latest] alone. [startedHere]: this phone minted the
 * session's id (it started the call), so it hosts the call's Wi-Fi Direct lane when it can (ADR 2026-12.fc65); false
 * once glare moves it to another's session.
 */
data class GroupCallState(
    val id: String,
    val groupId: String,
    val members: List<String>,
    val joinedAt: Long,
    val heard: Map<String, Long> = emptyMap(),
    val muted: Boolean = false,
    val endedAt: Long? = null,
    val callId: String = id,
    val kid: Int = 0,
    val inCall: Set<String> = emptySet(),
    val startedHere: Boolean = false,
    val spoke: Set<String> = emptySet(),
) {
    val tag: Int get() = TalkWire.tagOf(id)

    /** Who is listed in the call besides this phone, on the call screen and the thread's card: [inCall] and [spoke]. */
    val connected: Set<String> get() = inCall + spoke
}

/**
 * A call on group [groupId] this phone is not in, as its members' beacons show it (ADR 2026-11.ry36): session [sid] and
 * the [members] whose live HERE names it, each heard within [GroupCallManager.OFFER_MS] and not left since. What the
 * heads-up and the thread's band offer, and what joining the group's call joins.
 */
data class GroupCallOffer(
    val groupId: String,
    val sid: String,
    val members: Set<String>,
)

/**
 * This phone left session [sid] of group [groupId] (ADR 2026-11.ry36). Its LEAVE goes out under [kid], the key it last
 * beaconed, unless [sendLeave] is false (the caller sends it itself, before the group is left). [callId] is the join's
 * own id, joined [joinedAt] and left [endedAt]; [moved] says a glare switch left it, and the call goes on in another.
 */
data class GroupCallLeft(
    val groupId: String,
    val sid: String,
    val kid: Int,
    val callId: String,
    val joinedAt: Long,
    val endedAt: Long,
    val sendLeave: Boolean = true,
    val moved: Boolean = false,
)

/**
 * One opened `gcall` beacon (ADR 2026-11.ry36), as the mesh hands it to [GroupCallManager.onBeacon]: session [sid]'s
 * [phase] from its sender, under the sender's talk key [kid], whose 32 bytes [k] a [HERE] carries and a [LEAVE] does not.
 * The mesh zeroes [k] once the call returns, and the call layer keeps a copy of what it keeps. Its [toString] never shows
 * [k].
 */
class GroupBeacon(
    val sid: String,
    val phase: Int,
    val kid: Int,
    val k: ByteArray?,
) {
    override fun toString(): String = "GroupBeacon($sid, ${if (phase == HERE) "here" else "leave"}, kid=${Integer.toHexString(kid)})"

    companion object {
        /** In the session, with the sender's talk key: sent on joining, on each new key and every 20 s. */
        const val HERE = 0

        /** Gone from the session, naming the key it last beaconed and carrying none. */
        const val LEAVE = 1
    }
}

/**
 * One speaker's talk key for one join of a group session (the group frame, `gtalk`): [kid] names it on every chunk, [k]
 * is its 32 bytes. Minted afresh at each join and on each rekey, so a speaker's burst numbers, which restart at 0, never
 * meet an old key. Held in memory only and zeroed when the session ends; its [toString] never shows [k].
 */
class TalkKey(
    val kid: Int,
    val k: ByteArray,
) {
    fun wipe() = k.fill(0)

    override fun toString(): String = "TalkKey(kid=${Integer.toHexString(kid)})"
}

/** A member's talk key held for the joined session [sid] ([GroupCallManager.talkKey]): a copy of its bytes [k]. */
class SessionKey(
    val sid: String,
    val k: ByteArray,
) {
    override fun toString(): String = "SessionKey($sid)"
}

/**
 * What [GroupCallManager.laneKey] holds for a lane invite's (sender, kid) (ADR 2026-12.fc65): the key it opens under
 * ([Newest]), or why there is none. The mesh holds an invite under an [Unknown] kid until that sender's key arrives, and
 * drops it otherwise.
 */
sealed interface LaneKeyLookup {
    /** The sender's newest key in the joined session [sid] of group [groupId]: a copy, which the mesh zeroes once used. */
    class Newest(
        val groupId: String,
        val sid: String,
        val k: ByteArray,
    ) : LaneKeyLookup {
        override fun toString(): String = "LaneKeyLookup.Newest($sid)"
    }

    /** The sender has a newer key, or retired this one: an invite under it is out of date. */
    data object Outlived : LaneKeyLookup

    /** The joined session holds no such key of the sender's (yet). */
    data object Unknown : LaneKeyLookup

    /** This phone has joined no session, or the sender is not one of its members. */
    data object NotJoined : LaneKeyLookup
}

/** What [GroupCallManager.join] came to. */
enum class GroupJoin {
    JOINED,

    // Already in this session: nothing changed.
    ALREADY,

    // A 1:1 call, or another group's session, holds the phone: one call at a time.
    BUSY,

    // The group has no other member to talk to.
    NO_MEMBERS,

    // This build runs no group walkie.
    OFF,
}

/**
 * The group walkie (experimental, ADR 2026-11.ry36, docs/VOICE_CALLS.md §3.15): a half-duplex channel on a group that
 * every member who joins hears, beside [CallManager], which stays 1:1. A call is a session whose id its starter mints;
 * its members announce it by their `gcall` beacons, and each burst is one signed `gtalk` frame per link under the
 * speaker's talk key, which its HERE beacon carries.
 *
 * - **Beacons** ([onBeacon]) come from every group this phone holds, joined or not. Each member is in one session of a
 *   group at a time, the one its newest-stamped beacon names: a recorded older beacon re-aired later, a HERE behind the
 *   member's LEAVE included, is ordered below it and changes nothing. A session this phone is not in is an [offers] row.
 * - **Glare:** a group has one session. A joined phone moves to another session of its group when more members are in
 *   it, or as many and its id orders first, once one of them beaconed it twice, at most once a [GLARE_FLOOR_MS] and
 *   [GLARE_PER_HOUR] times an hour: each move seals a LEAVE and a new HERE on the group's sender-key ratchet, so a member
 *   grinding ever-smaller ids must not spend the phone's chain (the design passes of 2026-11-26).
 * - **Rekey:** a change of the group's roster ([setMembers]) mints a new own key, which the next HERE carries, sealed
 *   after the departure's forced rekey, at most once a [REKEY_FLOOR_MS] and [REKEYS_PER_DAY] times a day, since each
 *   mints an epoch; a blocked or unaccepted member is only left out of what plays.
 * - **Leaving** ([leave]) emits a [GroupCallLeft] on [left]: the app sends the LEAVE (the thread's card follows [latest]).
 *
 * One call at a time: [busyElsewhere] says a 1:1 call is live, and [CallManager] asks [state] the same of a session here.
 * Pure, clocked by its caller ([tick] for time passing without a beacon) and thread-safe, so `GroupCallManagerTest` runs
 * it on the JVM.
 */
@Suppress("LargeClass", "TooManyFunctions") // one session's state machine: join, beacons, keys, floors, glare, roster, leave, casts
class GroupCallManager(
    private val enabled: Boolean,
    private val busyElsewhere: () -> Boolean,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val newId: () -> String = { FrameId.new() },
    private val log: (String) -> Unit = {},
    private val mintKey: () -> TalkKey = ::freshKey,
) {
    private val lock = Any()

    // This phone's talk key for the joined session, the members' by sender (the latest two kids each), and each
    // (sender, kid)'s replay floor: all under [lock], all gone with the session.
    private var own: TalkKey? = null
    private val keys = HashMap<String, ArrayDeque<Held>>()
    private val floors = HashMap<Pair<String, Int>, Floor>()

    // A member's kids retired in this session: never taken again, so a recorded beacon cannot bring one back.
    private val retired = HashMap<String, MutableSet<Int>>()

    // The floors and retired kids of the session last left, and when: a phone that leaves and joins again inside
    // [KEEP_AFTER_LEAVE_MS] takes them back, so the speaker's same key, beaconed again, does not come back with an empty
    // floor its recorded chunks could replay into.
    private var keptFloors: Map<Pair<String, Int>, Floor> = emptyMap()
    private var keptRetired: Map<String, Set<Int>> = emptyMap()
    private var keptAt = Long.MIN_VALUE

    // The joined session's roster (the group's members less departed ones) and the group's roster clock, as last handed,
    // and whether either changed since the own key was minted: a rekey is then due ([rekeyIfDue]).
    private var roster: Set<String> = emptySet()
    private var rosterClock: Long? = null
    private var rekeyDue = false

    // The members the own key may go to: the roster it was minted for, less everyone who has left the roster since. A
    // pairwise HERE hands the key only to one of them, or to a member whose rejoin was inside the group's rejoin-rekey
    // floor, who is sent that epoch's seed anyway (ADR 2026-11.ry36's amendment, the crypto design pass of 2026-11-27).
    // A member who left meanwhile and came back past the floor is never handed a key minted while they were out.
    private var entitled: Set<String> = emptySet()

    // The roster the own key was minted for, whole: [entitled] smaller than it means someone has left the roster since,
    // and the key may not be cast ([castKeySafe]).
    private var keyRoster: Set<String> = emptySet()

    // The members owed this phone's HERE sealed to them alone ([PairwiseWindows]).
    private val pairwise = PairwiseWindows()

    // A member's key, the stamp of the first beacon this session took it from and the newest, on the member's own clock.
    private class Held(
        val key: TalkKey,
        var stamp: Long,
    ) {
        val firstStamp = stamp
    }

    // The newest burst taken under a key, and the chunks of it taken: an older burst, or a chunk again, is a replay.
    private class Floor(
        var b: Int,
    ) {
        val q = HashSet<Int>()
    }

    // What a member's newest beacon on a group said: its session, key, stamp (the member's clock) and when it came (ours),
    // whether it was a LEAVE, how many beacons of [sid] the member sent in a row and since when (ours), a HERE's key, for a
    // join of [sid] to open its chunks at once rather than at the next beacon (wiped once the member is no longer live in
    // it), and whether its HERE said it holds a spool cast ticket ([castUnlocked], ADR 2026-12.f92p; never on a LEAVE).
    private class Seen(
        val sid: String,
        val kid: Int,
        val stamp: Long,
        val at: Long,
        val left: Boolean,
        val count: Int,
        val since: Long,
        var key: TalkKey?,
        val cast: Boolean = false,
    ) {
        fun live(now: Long): Boolean = !left && now - at <= OFFER_MS

        // Whether a LEAVE of this HERE's session names another key than this one: an earlier join's.
        fun anotherKeyThan(leave: GroupBeacon): Boolean = !left && sid == leave.sid && kid != leave.kid
    }

    // By group, then member: kept [TOMB_MS] past a member's last beacon, so a recording re-aired once the mesh's dedup has
    // forgotten it still orders below the newest. Bounded by the groups held and their current members (the mesh takes a
    // beacon only from one).
    private val seen = HashMap<String, HashMap<String, Seen>>()

    // Each group's glare switches within the hour, and its roster rekeys within the day, on this phone's clock.
    private val switches = HashMap<String, ArrayDeque<Long>>()
    private val rekeys = HashMap<String, ArrayDeque<Long>>()

    private val _state = MutableStateFlow<GroupCallState?>(null)
    private val _latest = MutableStateFlow<GroupCallState?>(null)
    private val _offers = MutableStateFlow<Map<String, GroupCallOffer>>(emptyMap())
    private val _left = MutableSharedFlow<GroupCallLeft>(extraBufferCapacity = LEFT_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The session this phone is in, or null. */
    val state: StateFlow<GroupCallState?> = _state.asStateFlow()

    /**
     * The session this phone is in, or the last it left (its [GroupCallState.endedAt] set), for the call surfaces to draw
     * its end as they draw a call's; null before the first.
     */
    val latest: StateFlow<GroupCallState?> = _latest.asStateFlow()

    /**
     * By group, the call this phone could join: of a group's sessions it is not in, the one most members are live in
     * (ties to the id that orders first). None for the group of the joined session, whose other sessions glare decides.
     */
    val offers: StateFlow<Map<String, GroupCallOffer>> = _offers.asStateFlow()

    /** Each session this phone left, as it leaves it: for its LEAVE. */
    val left: SharedFlow<GroupCallLeft> = _left.asSharedFlow()

    // Every change of the session, under [lock]: the joined one, and the latest with it.
    private fun publish(s: GroupCallState?) {
        _state.value = s
        if (s != null) _latest.value = s
    }

    /** Opens a new session on [groupId] with its other [members]: its id once joined, else why not. */
    fun start(
        groupId: String,
        members: List<String>,
        roster: Set<String> = members.toSet(),
    ): Pair<GroupJoin, String?> {
        val id = newId()
        val joined = join(id, groupId, members, roster, started = true)
        return joined to id.takeIf { joined == GroupJoin.JOINED }
    }

    /**
     * Joins [groupId]'s call: the session its [offers] row names, or a new one when there is none. Its id once joined (or
     * already joined), else why not.
     */
    fun enter(
        groupId: String,
        members: List<String>,
        roster: Set<String> = members.toSet(),
    ): Pair<GroupJoin, String?> {
        val offered = synchronized(lock) { offerOf(groupId, clock())?.sid }
        val id = offered ?: newId()
        val joined = join(id, groupId, members, roster, started = offered == null)
        return joined to id.takeIf { joined == GroupJoin.JOINED || joined == GroupJoin.ALREADY }
    }

    /**
     * Joins session [id] on [groupId], whose other members are [members] and whose roster is [roster]; [started] when this
     * phone minted [id].
     */
    fun join(
        id: String,
        groupId: String,
        members: List<String>,
        roster: Set<String> = members.toSet(),
        started: Boolean = false,
    ): GroupJoin {
        if (!enabled) return GroupJoin.OFF
        val others = members.distinct()
        if (others.isEmpty()) return GroupJoin.NO_MEMBERS
        synchronized(lock) {
            val current = _state.value
            if (current?.id == id) return GroupJoin.ALREADY
            if (current != null || busyElsewhere()) return GroupJoin.BUSY
            val now = clock()
            if (now - keptAt <= KEEP_AFTER_LEAVE_MS) {
                floors.putAll(keptFloors)
                keptRetired.forEach { (member, kids) -> retired.getOrPut(member) { HashSet() } += kids }
            }
            val key = mintKey()
            own = key
            this.roster = roster
            entitled = roster
            keyRoster = roster
            rosterClock = null
            rekeyDue = false
            val s =
                GroupCallState(
                    id = id,
                    groupId = groupId,
                    members = others,
                    joinedAt = now,
                    callId = newId(),
                    kid = key.kid,
                    startedHere = started,
                )
            publish(s)
            takeSeenKeys(s, others, now)
            refresh(now)
        }
        log("group walkie: joined $id on $groupId with ${others.size} member(s)")
        return GroupJoin.JOINED
    }

    /** Leaves the session; false when there was none. */
    fun leave(): Boolean = end(sendLeave = true, groupId = null) != null

    /**
     * Leaves the session if it is on [groupId], before this phone leaves the group itself: the event goes out with
     * [GroupCallLeft.sendLeave] false and is returned, for the caller to send the LEAVE while the group is still held.
     */
    fun leaveGroup(groupId: String): GroupCallLeft? = end(sendLeave = false, groupId = groupId)

    // Ends the joined session (on [groupId] only, where one is named) and emits what was left.
    private fun end(
        sendLeave: Boolean,
        groupId: String?,
    ): GroupCallLeft? {
        val left =
            synchronized(lock) {
                val s = _state.value?.takeIf { groupId == null || it.groupId == groupId } ?: return null
                val now = clock()
                val kid = own?.kid ?: s.kid
                publish(null)
                _latest.value = s.copy(endedAt = now)
                forgetKeys(now)
                refresh(now)
                GroupCallLeft(s.groupId, s.id, kid, s.callId, s.joinedAt, now, sendLeave)
            }
        _left.tryEmit(left)
        log("group walkie: left ${left.sid}")
        return left
    }

    /** This phone's talk key for the joined session, for its chunks and its beacon; null outside a session. */
    fun ownKey(): TalkKey? = synchronized(lock) { own }

    /**
     * Whether some other member in the joined session ([GroupCallState.inCall]) said, in its newest HERE of that session,
     * that it holds a spool cast ticket (`GroupTalkKeyPayload.c`, ADR 2026-12.f92p): on a spool that gates casts by ticket,
     * one live supporter there unlocks every caster's chunks (C-7.7-9). A beacon never waits on it: it goes to a gated
     * spool regardless, so the call reaches a supporter who is not in it yet (#380). A HERE that is not the member's
     * newest never sets it, its LEAVE or another session's HERE ends it, and so does dropping out of
     * [GroupCallState.inCall] (its HERE gone quiet past [OFFER_MS], or the member no longer among
     * [GroupCallState.members]). False outside a session. Cheap, for a read per chunk.
     */
    fun castUnlocked(): Boolean =
        synchronized(lock) {
            val s = _state.value ?: return false
            val table = seen[s.groupId] ?: return false
            val now = clock()
            s.inCall.any { member -> table[member]?.let { it.cast && it.sid == s.id && it.live(now) } == true }
        }

    /**
     * Whether this phone's own talk key may be cast into the group's scope (ADR 2026-12.f92p): false once someone in the
     * roster the key was minted for has left the group's roster since, while the rekey that departure made due is held back
     * by [REKEY_FLOOR_MS] or [REKEYS_PER_DAY]. A member who left still opens every cast into the scope until its re-mint
     * lands, so nothing under a key they held may be cast; the radios still carry it, as ADR 2026-11.ry36 accepts. The next
     * own key, minted for the roster then held (a rekey, a glare move, a new join), makes it true again. A roster that only
     * grew (a new member, a rejoin) leaves it as it was: only a departure takes a member out of what the key was minted for.
     * False outside a session. Cheap, for a read per chunk.
     */
    fun castKeySafe(): Boolean = synchronized(lock) { own != null && entitled.containsAll(keyRoster) }

    /**
     * [memberId] came back to [groupId] by their own signed frame, and the rejoin committed (`InboundPipeline.reconcileGroup`);
     * [floored] when it was inside the group's rejoin-rekey floor (ADR 2026-09.v6fu), so the group's chains were not
     * rekeyed and the rejoiner is sent our current seed. Their own leave dropped every group chain they held, so they may
     * open none of our HEREs: while this phone is in a session of [groupId], it opens a pairwise window toward them
     * ([PairwiseWindows]). Never from a third party's roster: only the member's own rejoin calls this.
     */
    fun onRejoin(
        groupId: String,
        memberId: String,
        floored: Boolean,
    ) = synchronized(lock) {
        val s = _state.value?.takeIf { it.groupId == groupId } ?: return@synchronized
        val key = own ?: return@synchronized
        if (pairwise.open(groupId, memberId, s.id, key.kid, rejoinFloored = floored, clock())) {
            log("group walkie: $memberId rejoined $groupId${if (floored) " inside the floor" else ""}; our here goes to them pairwise")
        }
    }

    /**
     * The members of [groupId] this phone owes its HERE for session [sid] sealed to them alone, now (ADR 2026-11.ry36's
     * amendment): an open window, a member of the session the caller still hands, the budget, and the key's roster rule —
     * the own key goes only to a member of the roster it was minted for who has not left since, or to one whose rejoin was
     * inside the floor. Empty outside the session.
     */
    fun pairwiseDue(
        groupId: String,
        sid: String,
    ): List<String> =
        synchronized(lock) {
            val s = _state.value?.takeIf { it.groupId == groupId && it.id == sid } ?: return emptyList()
            val key = own ?: return emptyList()
            pairwise.due(groupId, sid, key.kid, clock()) { member, floored -> mayHand(s, member, floored) }
        }

    /**
     * Whether [memberId] is still owed a pairwise HERE for [sid] under own key [kid]: [pairwiseDue]'s rule, read again by
     * the seal under its own lock (`MeshManager.sendGroupTalkKeyTo`), so a rekey, a departure or a leave between the round
     * and the seal sends nothing.
     */
    fun owesPairwise(
        groupId: String,
        sid: String,
        memberId: String,
        kid: Int,
    ): Boolean =
        synchronized(lock) {
            val s = _state.value?.takeIf { it.groupId == groupId && it.id == sid } ?: return false
            if (own?.kid != kid) return false
            pairwise.owes(groupId, sid, memberId, kid, clock()) { member, floored -> mayHand(s, member, floored) }
        }

    /** One pairwise HERE went to [memberId] of [groupId]: booked against their hourly budget. */
    fun pairwiseSent(
        groupId: String,
        memberId: String,
    ) = synchronized(lock) { pairwise.sent(groupId, memberId, clock()) }

    // Under [lock]: whether the joined session [s] may hand its own key to [member] pairwise.
    private fun mayHand(
        s: GroupCallState,
        member: String,
        floored: Boolean,
    ): Boolean = member in s.members && (member in entitled || floored)

    // Under [lock]: the newest HERE from [senderId] naming [sid], while this phone is in [s]. One for another session of
    // the group, from a member of [s], says the member is not in ours and may never have opened our HERE (a member whose
    // leave this phone never heard, or one that came back and started a call of its own): a window opens, floored as their
    // latest rejoin was. One for [s] itself closes nothing: it says the member is in our session, not that it holds our
    // key, since it may have entered from an offer our HERE had not reached yet (glare counts the HEREs it opened). Closing
    // there stranded it, our HERE sealed on a group chain it no longer holds (the lab sweep of 2026-12-01), so the window
    // runs to its age, a rekey, a leave or the member's budget.
    private fun pairwiseOnHere(
        s: GroupCallState,
        senderId: String,
        sid: String,
        now: Long,
    ) {
        if (sid == s.id) return
        val key = own ?: return
        if (senderId in s.members) pairwise.open(s.groupId, senderId, s.id, key.kid, rejoinFloored = null, now)
    }

    /**
     * One opened `gcall` beacon from [senderId] on [groupId], [stamp] its signed `sentAt` on the sender's clock; true when
     * it gave the joined session a key. The mesh hands every beacon of a group this phone holds, from a current, accepted,
     * unblocked member. A session id that is not one [FrameId.new] mints, a HERE without a 32-byte key and a LEAVE with
     * one are refused. A beacon stamped at or before the member's newest is a copy or a recording: it never moves where
     * the member is, a HERE behind the member's LEAVE of its session gives no key, and an older LEAVE retires only a key
     * the member has since outlived, never its newest. A newer LEAVE naming another key than the member's newest HERE of
     * the session is an earlier join's, stamped after the member joined again: it retires that key and older ones, and
     * leaves the member in the session.
     *
     * [cast] is a HERE's sealed cast flag (ADR 2026-12.f92p): the member held a spool cast ticket as it sealed this key's
     * HERE. Only a HERE taken as the member's newest records it, a LEAVE clears it, and a HERE under the same session and
     * kid as the member's newest keeps a true one: that kid's group HERE is sealed once, so a false beside it is the
     * pairwise copy of the same key, which carries no flag ([castUnlocked]).
     */
    @Suppress("ReturnCount", "CyclomaticComplexMethod", "LongMethod") // a ladder of refusals, then one rule per phase
    fun onBeacon(
        senderId: String,
        groupId: String,
        beacon: GroupBeacon,
        stamp: Long,
        cast: Boolean = false,
    ): Boolean {
        if (!enabled || FrameId.toBytesOrNull(beacon.sid) == null) return false
        val k = beacon.k
        when (beacon.phase) {
            GroupBeacon.HERE -> if (k == null || k.size != KEY_BYTES) return false
            GroupBeacon.LEAVE -> if (k != null && k.isNotEmpty()) return false
            else -> return false
        }
        val (took, events) =
            synchronized(lock) {
                val now = clock()
                purge(now)
                val table = seen.getOrPut(groupId) { HashMap() }
                val before = table[senderId]
                val newest = before == null || stamp > before.stamp
                val s = _state.value?.takeIf { it.groupId == groupId }
                var took = false
                if (beacon.phase == GroupBeacon.HERE) {
                    val bytes = checkNotNull(k)
                    if (newest) {
                        before?.key?.wipe()
                        val again = before != null && !before.left && before.sid == beacon.sid
                        val count = if (again) before.count + 1 else 1
                        val since = if (again) before.since else now
                        val flagged = cast || (again && before.kid == beacon.kid && before.cast)
                        table[senderId] =
                            Seen(
                                beacon.sid,
                                beacon.kid,
                                stamp,
                                now,
                                left = false,
                                count,
                                since,
                                TalkKey(beacon.kid, bytes.copyOf()),
                                flagged,
                            )
                    }
                    // A HERE behind the member's LEAVE of the same session is a recording: it gives no key.
                    val leftSince = !newest && before.left && before.sid == beacon.sid
                    if (s?.id == beacon.sid && !leftSince) took = takeKey(s, senderId, beacon.kid, bytes, stamp)
                    if (newest && s != null) pairwiseOnHere(s, senderId, beacon.sid, now)
                } else if (newest && before?.anotherKeyThan(beacon) == true) {
                    // A LEAVE naming a key older than the member's newest HERE of the session is an earlier join's, sent
                    // after the member joined again (the app sends it once the leave settles): that key goes, not the member.
                    if (s?.id == beacon.sid) retireUpTo(senderId, beacon.kid)
                } else if (newest) {
                    before?.key?.wipe()
                    table[senderId] = Seen(beacon.sid, beacon.kid, stamp, now, left = true, count = 0, since = now, key = null)
                    if (s?.id == beacon.sid) retireAll(senderId)
                } else if (s?.id == beacon.sid) {
                    retireIfOutlived(senderId, beacon.kid)
                }
                val events = s?.let { glare(it, now) }.orEmpty()
                refresh(now)
                took to events
            }
        events.forEach { _left.tryEmit(it) }
        return took
    }

    /**
     * A member's talk key from its beacon (`gcall`), [stamp] the beacon's signed `sentAt` on the member's own clock: taken
     * only for the joined session ([groupId] and [sid] its own) from one of its members. Keys are ordered by their newest
     * beacon's stamp, so a recorded older beacon can neither add a key nor push a newer one out; a key a newer one has
     * outlived by [KEY_OVERLAP_MS] retires, and a retired kid is never taken again in the session. False when refused.
     * [onBeacon]'s HERE for the joined session.
     */
    fun onTalkKey(
        senderId: String,
        groupId: String,
        sid: String,
        kid: Int,
        k: ByteArray,
        stamp: Long,
    ): Boolean =
        synchronized(lock) {
            val s = _state.value ?: return false
            if (s.groupId != groupId || s.id != sid) return false
            takeKey(s, senderId, kid, k, stamp)
        }

    // Under [lock]: [onTalkKey]'s rule for the joined session [s].
    @Suppress("ReturnCount") // a ladder of refusals ahead of the one take
    private fun takeKey(
        s: GroupCallState,
        senderId: String,
        kid: Int,
        k: ByteArray,
        stamp: Long,
    ): Boolean {
        if (senderId !in s.members || k.size != KEY_BYTES) return false
        if (retired[senderId]?.contains(kid) == true) return false
        val held = keys.getOrPut(senderId) { ArrayDeque() }
        val known = held.firstOrNull { it.key.kid == kid }
        if (known != null) {
            known.stamp = maxOf(known.stamp, stamp)
        } else {
            if (held.any { it.stamp >= stamp }) return false
            held.addLast(Held(TalkKey(kid, k.copyOf()), stamp))
        }
        retireStale(senderId, held)
        return true
    }

    // Under [lock]: [senderId]'s keys a newer one has outlived, and any past the latest two, retired for the session.
    private fun retireStale(
        senderId: String,
        held: ArrayDeque<Held>,
    ) {
        val newest = held.maxOf { it.stamp }
        val stale = held.filter { it.stamp < newest - KEY_OVERLAP_MS }.toMutableList()
        val byAge = held.sortedBy { it.stamp }
        stale += byAge.take((held.size - stale.size - KEYS_PER_MEMBER).coerceAtLeast(0)).filter { it !in stale }
        stale.forEach { retire(senderId, it) }
    }

    // Under [lock]: one of [senderId]'s keys gone for the session, its kid never taken again.
    private fun retire(
        senderId: String,
        gone: Held,
    ) {
        keys[senderId]?.remove(gone)
        floors.remove(senderId to gone.key.kid)
        retired.getOrPut(senderId) { HashSet() } += gone.key.kid
        gone.key.wipe()
    }

    // Under [lock]: every key of [senderId]'s, retired (its LEAVE, or it left the session's members).
    private fun retireAll(senderId: String) {
        keys[senderId]?.toList()?.forEach { retire(senderId, it) }
        keys.remove(senderId)
    }

    // Under [lock]: [senderId]'s key [kid] and every one held no newer than it, retired; [kid] even where none was held, so
    // a recorded HERE of it never gives it back.
    private fun retireUpTo(
        senderId: String,
        kid: Int,
    ) {
        val held = keys[senderId]
        val target = held?.firstOrNull { it.key.kid == kid }
        if (target != null) held.filter { it.stamp <= target.stamp }.forEach { retire(senderId, it) }
        retired.getOrPut(senderId) { HashSet() } += kid
    }

    // Under [lock]: [senderId]'s key [kid], retired only when it holds a newer one (an older LEAVE, behind a rejoin's HERE).
    private fun retireIfOutlived(
        senderId: String,
        kid: Int,
    ) {
        val held = keys[senderId] ?: return
        val target = held.firstOrNull { it.key.kid == kid } ?: return
        if (held.any { it.stamp > target.stamp }) retire(senderId, target)
    }

    /** The key [senderId]'s chunks under [kid] open with, and the session it is for; null when this session holds none. */
    fun talkKey(
        senderId: String,
        kid: Int,
    ): SessionKey? =
        synchronized(lock) {
            val s = _state.value ?: return null
            keys[senderId]?.firstOrNull { it.key.kid == kid }?.let { SessionKey(s.id, it.key.k.copyOf()) }
        }

    /**
     * Whether a chunk from [senderId] cast into [groupId]'s scope could open here (ADR 2026-12.f92p): this phone is in a
     * session of that group and holds a talk key of the sender's. A group's `gtalk` cast it could not is dropped before
     * its signature is checked (`ScopeSync.groupTalkWanted`), so a member casting junk costs nobody a verify. Cheap.
     */
    fun hearsFrom(
        groupId: String,
        senderId: String,
    ): Boolean =
        synchronized(lock) {
            _state.value?.groupId == groupId && keys[senderId]?.isNotEmpty() == true
        }

    /**
     * The key a lane invite (ADR 2026-12.fc65) from [senderId] under [kid] opens with: [LaneKeyLookup.Newest] only when
     * [kid] is the newest key this session holds of the sender's (its newest beacon stamp), so an invite under a key the
     * sender has since replaced never moves a member to an older lane; [LaneKeyLookup.Outlived] for a key held but not the
     * newest, or retired; [LaneKeyLookup.Unknown] for one not held yet; [LaneKeyLookup.NotJoined] with no session, or a
     * sender not in it.
     */
    fun laneKey(
        senderId: String,
        kid: Int,
    ): LaneKeyLookup =
        synchronized(lock) {
            val s = _state.value ?: return LaneKeyLookup.NotJoined
            if (senderId !in s.members) return LaneKeyLookup.NotJoined
            val held = keys[senderId].orEmpty()
            val target = held.firstOrNull { it.key.kid == kid }
            when {
                target == null && retired[senderId]?.contains(kid) == true -> LaneKeyLookup.Outlived
                target == null -> LaneKeyLookup.Unknown
                held.any { it.stamp > target.stamp } -> LaneKeyLookup.Outlived
                else -> LaneKeyLookup.Newest(s.groupId, s.id, target.key.k.copyOf())
            }
        }

    /**
     * Whether a group frame's chunk ([b], [q] of the session tagged [tag]) from [senderId] under [kid], signed [sentAt] on
     * the speaker's clock, plays: the session it belongs to, or null. The sender must be a member of the joined session,
     * the key held and the chunk new under it: a burst older than the newest taken, or a chunk taken already, is a replay
     * (anyone in range can air a recorded frame again once the mesh's dedup window has passed), and so is one stamped
     * more than [BEACON_SLACK_MS] before the first beacon this session took its key from. No restart allowance: a
     * speaker that joins again mints a new key. Notes the member heard, at most once per [HEARD_STEP_MS].
     */
    @Suppress("ReturnCount") // a ladder of refusals ahead of the one admit
    fun admit(
        senderId: String,
        kid: Int,
        tag: Int,
        b: Int,
        q: Int,
        sentAt: Long,
    ): String? {
        val now = clock()
        synchronized(lock) {
            val s = _state.value ?: return null
            if (s.tag != tag || senderId !in s.members) return null
            val held = keys[senderId]?.firstOrNull { it.key.kid == kid } ?: return null
            if (sentAt < held.firstStamp - BEACON_SLACK_MS) return null
            val floor = floors[senderId to kid]
            when {
                floor == null || b > floor.b -> floors[senderId to kid] = Floor(b).apply { this.q += q }
                b == floor.b && floor.q.add(q) -> Unit
                else -> return null
            }
            noteHeard(s, senderId, now)
            return s.id
        }
    }

    // Under [lock]: [senderId]'s chunk admitted to [s], noted at most once per [HEARD_STEP_MS]. A chunk under a key this
    // session took from a HERE naming it, tagged for it, puts the speaker in it ([GroupCallState.spoke]), unless her
    // newest beacon says otherwise ([inSession]: a burst still in flight after she moved).
    private fun noteHeard(
        s: GroupCallState,
        senderId: String,
        now: Long,
    ) {
        val last = s.heard[senderId]
        if (last != null && now - last < HEARD_STEP_MS) return
        val spoke = if (inSession(s, seen[s.groupId], senderId)) s.spoke + senderId else s.spoke
        publish(s.copy(heard = s.heard + (senderId to now), spoke = spoke))
    }

    /**
     * The joined session's [members] as the group now holds them (its roster less departed, blocked and unaccepted
     * members), its [roster] (less departed alone) and its [clock], a number that moves on every leave and rejoin the
     * group applies (`GroupRepository.observeRosterClock`), so a leave and a rejoin that settle into one roster still
     * count; null where the caller has none, as at the join, whose first clock then sets the mark. A member no longer
     * among [members] is dropped and every key of theirs retires, so a join soon after, which brings the retired kids
     * back, never takes one of them again from a recorded beacon without its floor. A member added is taken, with the
     * key its live HERE carried. A change of [roster] or [clock] makes a new own key due for the next HERE ([rekeyIfDue]).
     * For someone who left the group, the mesh seals it after the departure's forced rekey (ADR 2026-10.xgwj), so the
     * member who left opens nothing spoken under it. For someone who came back, it is a HERE they can open: their leave
     * dropped every chain they held, and the HERE before may be sealed under an epoch nobody can serve them again.
     */
    fun setMembers(
        members: List<String>,
        roster: Set<String>,
        clock: Long? = null,
    ) = synchronized(lock) {
        val s = _state.value ?: return@synchronized
        val now = clock()
        val kept = members.distinct()
        (s.members - kept.toSet()).forEach { gone ->
            retireAll(gone)
            floors.keys.removeAll { it.first == gone }
            pairwise.close(gone)
        }
        val clockMoved = rosterClock?.let { before -> clock != null && clock != before } == true
        if (roster != this.roster || clockMoved) rekeyDue = true
        this.roster = roster
        // Whoever has left the roster since the key was minted is no longer entitled to it, even once back.
        entitled = entitled intersect roster
        if (clock != null) rosterClock = clock
        val next =
            rekeyIfDue(s.copy(members = kept, heard = s.heard.filterKeys { it in kept }, spoke = s.spoke intersect kept.toSet()), now)
        if (next != s) publish(next)
        takeSeenKeys(next, kept - s.members.toSet(), now)
        refresh(now)
    }

    /** Time passing without a beacon: members go quiet, offers end, and glare looks again. */
    fun tick() {
        val events =
            synchronized(lock) {
                val now = clock()
                purge(now)
                // Glare first: a move takes a due rekey with it.
                val events = _state.value?.let { glare(it, now) }.orEmpty()
                _state.value?.let { s -> rekeyIfDue(s, now).also { if (it != s) publish(it) } }
                refresh(now)
                events
            }
        events.forEach { _left.tryEmit(it) }
    }

    // Under [lock]: [s] under a new own key when the roster changed since the current key was minted and the group's
    // budget allows ([REKEY_FLOOR_MS], [REKEYS_PER_DAY]), else [s] as it is: a rekey held back is due again at the
    // next [tick]. Each rekey's HERE is the first seal after a departure's forced rekey, so it mints an epoch, and a
    // member flipping leave and rejoin must not make every joined phone mint one per flip: receivers adopt at most four
    // epochs a day from one sender (`GroupRatchetSessions.MAX_ADOPTIONS_PER_DAY`), past which its group frames go dark
    // for a day (the security review of 2026-11-26). Past the budget the key stays until the budget returns: a member who
    // left meanwhile can still open the call's beacons, and one who came back hears only if it is back within [OFFER_MS]
    // of the last HERE it heard from us, whose key its own phone kept ([takeSeenKeys]).
    private fun rekeyIfDue(
        s: GroupCallState,
        now: Long,
    ): GroupCallState {
        if (!rekeyDue || !rekeyAllowed(s.groupId, now)) return s
        book(rekeys, s.groupId, now)
        rekeyDue = false
        own?.wipe()
        val key = mintKey()
        own = key
        entitled = roster
        keyRoster = roster
        pairwise.closeAll()
        log("group walkie: ${s.id}'s roster changed; a new key")
        return s.copy(kid = key.kid)
    }

    // Under [lock]: the live members of [table] by the session they are in, among [members] where named.
    private fun sessionsOf(
        table: Map<String, Seen>,
        now: Long,
        members: Collection<String>? = null,
    ): Map<String, Set<String>> =
        table
            .filter { (member, seen) -> seen.live(now) && (members == null || member in members) }
            .entries
            .groupBy({ it.value.sid }, { it.key })
            .mapValues { it.value.toSet() }

    // Under [lock]: [groupId]'s session this phone is not in that most members are live in; of as many, the one heard
    // longest (a member grinding a fresh id per beacon is always the newest, so it never hides a call already going),
    // then the smaller id.
    private fun offerOf(
        groupId: String,
        now: Long,
    ): GroupCallOffer? {
        val table = seen[groupId] ?: return null
        val joined = _state.value?.id

        fun since(members: Set<String>): Long = members.minOf { table.getValue(it).since }
        return sessionsOf(table, now)
            .filterKeys { it != joined }
            .entries
            .maxWithOrNull(
                compareBy<Map.Entry<String, Set<String>>> { it.value.size }
                    .thenByDescending { since(it.value) }
                    .thenByDescending { it.key },
            )?.let { GroupCallOffer(groupId, it.key, it.value) }
    }

    // Under [lock]: whether the joined session [s] moves to another session of its group, and the LEAVE that move owes.
    @Suppress("ReturnCount") // a ladder of reasons to stay
    private fun glare(
        s: GroupCallState,
        now: Long,
    ): List<GroupCallLeft> {
        val table = seen[s.groupId] ?: return emptyList()
        val sessions = sessionsOf(table, now, s.members)
        // This phone is in its own session too.
        val ours = (sessions[s.id]?.size ?: 0) + 1
        val best =
            sessions
                .filterKeys { it != s.id }
                .entries
                .maxWithOrNull(compareBy<Map.Entry<String, Set<String>>> { it.value.size }.thenByDescending { it.key })
                ?: return emptyList()
        val theirs = best.value.size
        if (theirs < ours || (theirs == ours && best.key >= s.id)) return emptyList()
        // Honest glare is a session beaconed again every 20 s: one beacon, a replay or an id ground fresh for each beacon,
        // moves nothing.
        if (best.value.none { (table[it]?.count ?: 0) >= 2 }) return emptyList()
        // A move's HERE is a new key's first seal, so after a change of the roster it spends a rekey too: a member must not
        // turn its leaves into epochs through glare where the rekey budget holds them back.
        if (!allows(switches, s.groupId, now, GLARE_FLOOR_MS, GLARE_PER_HOUR, HOUR_MS)) return emptyList()
        if (rekeyDue && !rekeyAllowed(s.groupId, now)) return emptyList()
        book(switches, s.groupId, now)
        if (rekeyDue) book(rekeys, s.groupId, now)
        val leaving = GroupCallLeft(s.groupId, s.id, own?.kid ?: s.kid, s.callId, s.joinedAt, now, moved = true)
        forgetKeys(now)
        val key = mintKey()
        own = key
        entitled = roster
        keyRoster = roster
        rekeyDue = false
        val next = s.copy(id = best.key, kid = key.kid, heard = emptyMap(), startedHere = false, spoke = emptySet())
        publish(next)
        takeSeenKeys(next, next.members, now)
        log("group walkie: moved from ${s.id} to ${best.key} ($theirs in it against our $ours)")
        return listOf(leaving)
    }

    // Under [lock]: whether [groupId]'s book in [budget] allows one more at [now] — [floor] after the last, at most [max]
    // within [window]: a glare switch or a roster rekey, counted by [book].
    @Suppress("LongParameterList") // one budget's book and its three bounds
    private fun allows(
        budget: HashMap<String, ArrayDeque<Long>>,
        groupId: String,
        now: Long,
        floor: Long,
        max: Int,
        window: Long,
    ): Boolean {
        val recent = budget[groupId] ?: return true
        while (recent.isNotEmpty() && now - recent.first() > window) recent.removeFirst()
        if (recent.isNotEmpty() && now - recent.last() < floor) return false
        return recent.size < max
    }

    private fun rekeyAllowed(
        groupId: String,
        now: Long,
    ): Boolean = allows(rekeys, groupId, now, REKEY_FLOOR_MS, REKEYS_PER_DAY, DAY_MS)

    // Under [lock]: one spent from [groupId]'s book in [budget], at [now].
    private fun book(
        budget: HashMap<String, ArrayDeque<Long>>,
        groupId: String,
        now: Long,
    ) {
        budget.getOrPut(groupId) { ArrayDeque() }.addLast(now)
    }

    // Under [lock]: the keys [members]' live HEREs for [s] carried, taken as their beacons would give them.
    private fun takeSeenKeys(
        s: GroupCallState,
        members: Collection<String>,
        now: Long,
    ) {
        val table = seen[s.groupId] ?: return
        for (member in members) {
            val it = table[member] ?: continue
            val key = it.key
            if (it.sid == s.id && it.live(now) && key != null) takeKey(s, member, it.kid, key.k, it.stamp)
        }
    }

    // Under [lock]: members quiet past [OFFER_MS] lose the key they carried, and past [TOMB_MS] their row.
    private fun purge(now: Long) {
        val groupIds = seen.keys.toList()
        for (groupId in groupIds) {
            val table = seen.getValue(groupId)
            for (row in table.values) {
                if (!row.live(now)) {
                    row.key?.wipe()
                    row.key = null
                }
            }
            table.values.removeAll { now - it.at > TOMB_MS }
            if (table.isEmpty()) seen.remove(groupId)
        }
    }

    // Under [lock]: the offers, and the joined session's [GroupCallState.inCall] and [GroupCallState.spoke], as the beacons
    // and its chunks now stand.
    private fun refresh(now: Long) {
        val s = _state.value
        val offers =
            seen.keys
                .filter { it != s?.groupId }
                .mapNotNull { offerOf(it, now) }
                .associateBy { it.groupId }
        if (offers != _offers.value) _offers.value = offers
        if (s != null) {
            val table = seen[s.groupId]
            val inCall = table?.let { sessionsOf(it, now, s.members)[s.id] }.orEmpty()
            val spoke = spokeIn(s, table, now)
            if (inCall != s.inCall || spoke != s.spoke) publish(s.copy(inCall = inCall, spoke = spoke))
        }
    }

    // Under [lock]: [s]'s members heard within [OFFER_MS] whose newest beacon, if one is kept, is a HERE of [s] (live or
    // not): a LEAVE, or a beacon of another session, takes a member out at once, whatever she said before it.
    private fun spokeIn(
        s: GroupCallState,
        table: Map<String, Seen>?,
        now: Long,
    ): Set<String> =
        s.heard
            .filter { (member, at) -> member in s.members && now - at <= OFFER_MS && inSession(s, table, member) }
            .keys

    // Whether [member]'s newest kept beacon, if any, is a HERE of [s]: not a LEAVE, not another session's.
    private fun inSession(
        s: GroupCallState,
        table: Map<String, Seen>?,
        member: String,
    ): Boolean = table?.get(member)?.let { !it.left && it.sid == s.id } != false

    // Under [lock]: every key held, zeroed; the floors and retired kids kept aside for a join soon after.
    private fun forgetKeys(now: Long) {
        own?.wipe()
        own = null
        entitled = emptySet()
        keyRoster = emptySet()
        pairwise.closeAll()
        keys.values.forEach { held -> held.forEach { it.key.wipe() } }
        keys.clear()
        keptFloors = HashMap(floors)
        keptRetired = retired.mapValues { (_, kids) -> kids.toSet() }
        keptAt = now
        floors.clear()
        retired.clear()
    }

    /** Mutes the session's hands-free microphone, or unmutes it; false outside a session. */
    fun setMuted(muted: Boolean): Boolean =
        synchronized(lock) {
            val s = _state.value ?: return false
            if (s.muted != muted) publish(s.copy(muted = muted))
            true
        }

    companion object {
        /** How finely [GroupCallState.heard] follows a member's chunks. */
        const val HEARD_STEP_MS = 1_000L

        /** A talk key's bytes (AES-256). */
        const val KEY_BYTES = 32

        // A member's keys kept at once: the latest, and the one before for chunks still in flight.
        private const val KEYS_PER_MEMBER = 2

        /** How long a member's older key outlives a newer one's beacons, for its chunks still in flight. */
        const val KEY_OVERLAP_MS = 60_000L

        /**
         * How far before its key's first beacon this session a chunk may be stamped: a beacon period and some, for a
         * burst already under way when this phone took the key.
         */
        const val BEACON_SLACK_MS = 25_000L

        /**
         * How far a group walkie frame's signed `sentAt` (`gcall` and `gtalk`, the speaker's clock) may sit from this
         * phone's clock, either way, for the mesh to take it (`InboundPipeline.groupWalkieFresh`). It bounds a replay:
         * anyone in range can air a recorded frame again once the dedup window is flushed, and a phone holding no floor
         * for its key (one that joined late, was away or restarted) would play it, so a recording is good for a minute
         * at most, inside its one session. A speaker whose clock is further off is not heard, and the stale-drop count
         * shows it.
         */
        const val FRESH_MS = 60_000L

        /**
         * How long a session's floors and retired kids outlive leaving it: as long as a frame heard in it can still pass
         * the freshness check. Heard live, its stamp was at most [FRESH_MS] ahead of this phone's clock, so it is stale
         * [FRESH_MS] after that.
         */
        const val KEEP_AFTER_LEAVE_MS = 2 * FRESH_MS

        /** How long a member counts as in a session after its last HERE: three beacon periods. */
        const val OFFER_MS = 60_000L

        /** How long a member's newest beacon is kept, to order a recording below it: as long as one can pass [FRESH_MS]. */
        const val TOMB_MS = 2 * FRESH_MS

        /** The least time between two glare switches on a group. */
        const val GLARE_FLOOR_MS = FRESH_MS

        /** The most glare switches on a group in an hour: each seals two beacons, so a day's worth never mints an epoch. */
        const val GLARE_PER_HOUR = 3

        /** The least time between two roster rekeys on a group: a burst of departures settles into one key. */
        const val REKEY_FLOOR_MS = FRESH_MS

        /**
         * The most roster rekeys on a group in a day. Each mints an epoch on the group's sender-key ratchet, and receivers
         * adopt four a day from one sender: two leaves room for the chat's own advances.
         */
        const val REKEYS_PER_DAY = 2

        private const val HOUR_MS = 3_600_000L
        private const val DAY_MS = 24 * HOUR_MS
        private const val LEFT_BUFFER = 16
        private val random = SecureRandom()

        /** A fresh talk key: 32 random bytes, named by 4 more. */
        fun freshKey(): TalkKey = TalkKey(random.nextInt(), ByteArray(KEY_BYTES).also(random::nextBytes))
    }
}

/**
 * Bursts from a group session's several speakers put in one numbering, in the order each burst's first chunk came, so
 * one [TalkQueue] plays them one after another as they arrived. A speaker's bursts are numbered under the talk key they
 * came under (its kid): a phone that left and joined the session again mints a new key and counts its bursts from 0
 * again, so its new bursts must never land on the numbers its earlier ones took (#378). Under one key a burst whose
 * number is at or below one already numbered is late, and dropped, unless the speaker has been quiet for [restartMs];
 * a late chunk of a burst under an older key still finds that burst's number. Remembers the latest [keep] bursts of each
 * of a speaker's [kids] newest keys on their own, so one member opening burst after burst forgets only its own and never
 * another's playing one. Pure and not thread-safe (`GroupCallManagerTest`).
 */
class SpeakerBursts(
    private val keep: Int = KEEP,
    private val restartMs: Long = RESTART_MS,
    private val kids: Int = KIDS,
) {
    private class Run(
        var newest: Int,
        var lastAt: Long,
    ) {
        // Burst number to local number, oldest first.
        val numbers = LinkedHashMap<Int, Int>()
    }

    private val speakers = HashMap<Int, String>()

    // Per speaker, its runs by kid, oldest key first.
    private val bySpeaker = HashMap<String, LinkedHashMap<Int?, Run>>()
    private var next = 0

    /** The local number of [speaker]'s burst [b] under its talk key [kid], arriving at [at]; null when it is late. */
    fun number(
        speaker: String,
        b: Int,
        at: Long,
        kid: Int? = null,
    ): Int? {
        val runs = bySpeaker.getOrPut(speaker) { LinkedHashMap() }
        val known = runs[kid]
        known?.numbers?.get(b)?.let { local ->
            known.lastAt = at
            return local
        }
        if (known != null && b <= known.newest && at - known.lastAt < restartMs) return null
        val local = next++
        val run = known ?: Run(b, at).also { runs[kid] = it }
        run.newest = b
        run.lastAt = at
        run.numbers[b] = local
        speakers[local] = speaker
        while (run.numbers.size > keep) {
            val oldest = run.numbers.entries.first()
            run.numbers.remove(oldest.key)
            speakers.remove(oldest.value)
        }
        while (runs.size > kids) {
            val oldest = runs.entries.first()
            runs.remove(oldest.key)
            oldest.value.numbers.values
                .forEach { speakers.remove(it) }
        }
        return local
    }

    /** Who spoke the burst numbered [local], while it is remembered. */
    fun speakerOf(local: Int): String? = speakers[local]

    private companion object {
        // A speaker's bursts the player may hold at once (TalkQueue's MAX_BURSTS), and some.
        const val KEEP = 16

        // Past the queue's give-up on a burst whose last chunk never came (WalkiePolicy.END_MS), twice over.
        const val RESTART_MS = 2 * WalkiePolicy.END_MS

        // A speaker's keys whose bursts are remembered: the two it may hold at once (KEYS_PER_MEMBER) and one more.
        const val KIDS = 3
    }
}
