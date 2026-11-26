package app.getknit.knit.call

import app.getknit.knit.mesh.protocol.FrameId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom

/**
 * The group walkie session this phone is in (experimental, Phase 1 of the group mesh call: debug builds only, nothing
 * new on the wire): session [id] on group [groupId], heard by the group's other [members]. Each of their chunks is
 * tagged [tag] like a 1:1 session's ([TalkWire.tagOf]), and [heard] is when each member's last chunk came, on this
 * phone's clock, to within [GroupCallManager.HEARD_STEP_MS]. [muted] holds the hands-free microphone shut, as a call's
 * Mute does; [endedAt] is when this phone left it, on [GroupCallManager.latest] alone.
 */
data class GroupCallState(
    val id: String,
    val groupId: String,
    val members: List<String>,
    val joinedAt: Long,
    val heard: Map<String, Long> = emptyMap(),
    val muted: Boolean = false,
    val endedAt: Long? = null,
) {
    val tag: Int get() = TalkWire.tagOf(id)
}

/**
 * One speaker's talk key for one join of a group session (the group frame, `gtalk`): [kid] names it on every chunk, [k]
 * is its 32 bytes. Minted afresh at each join, so a speaker's burst numbers, which restart at 0, never meet an old key.
 * Held in memory only and zeroed when the session ends; its [toString] never shows [k].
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
 * The group walkie's session (experimental; the group mesh call's Phase 1): a half-duplex channel that every member of
 * a group who joins hears, beside [CallManager], which stays 1:1. In this phase a session is joined out of band (the
 * debug bridge names it), and each burst goes to every member as an ordinary pairwise `talk` frame, so nothing about
 * it is on the wire; a chunk from a member, tagged with the session's [GroupCallState.tag], belongs to it ([onTalk]).
 *
 * One call at a time: [busyElsewhere] says a 1:1 call is live, and [CallManager] asks [state] the same of a session
 * here. Pure, clocked by its caller and thread-safe, so `GroupCallManagerTest` runs it on the JVM.
 */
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

    private val _state = MutableStateFlow<GroupCallState?>(null)
    private val _latest = MutableStateFlow<GroupCallState?>(null)

    /** The session this phone is in, or null. */
    val state: StateFlow<GroupCallState?> = _state.asStateFlow()

    /**
     * The session this phone is in, or the last it left (its [GroupCallState.endedAt] set), for the call surfaces to draw
     * its end as they draw a call's; null before the first.
     */
    val latest: StateFlow<GroupCallState?> = _latest.asStateFlow()

    // Every change of the session, under [lock]: the joined one, and the latest with it.
    private fun publish(s: GroupCallState?) {
        _state.value = s
        if (s != null) _latest.value = s
    }

    /** Opens a new session on [groupId] with its other [members]: its id once joined, else why not. */
    fun start(
        groupId: String,
        members: List<String>,
    ): Pair<GroupJoin, String?> {
        val id = newId()
        val joined = join(id, groupId, members)
        return joined to id.takeIf { joined == GroupJoin.JOINED }
    }

    /** Joins session [id] on [groupId], whose other members are [members]. */
    fun join(
        id: String,
        groupId: String,
        members: List<String>,
    ): GroupJoin {
        if (!enabled) return GroupJoin.OFF
        val others = members.distinct()
        if (others.isEmpty()) return GroupJoin.NO_MEMBERS
        synchronized(lock) {
            val current = _state.value
            if (current?.id == id) return GroupJoin.ALREADY
            if (current != null || busyElsewhere()) return GroupJoin.BUSY
            publish(GroupCallState(id = id, groupId = groupId, members = others, joinedAt = clock()))
            own = mintKey()
            if (clock() - keptAt <= KEEP_AFTER_LEAVE_MS) {
                floors.putAll(keptFloors)
                keptRetired.forEach { (member, kids) -> retired.getOrPut(member) { HashSet() } += kids }
            }
        }
        log("group walkie: joined $id on $groupId with ${others.size} member(s)")
        return GroupJoin.JOINED
    }

    /** Leaves the session; false when there was none. */
    fun leave(): Boolean {
        val left =
            synchronized(lock) {
                val s = _state.value ?: return false
                publish(null)
                _latest.value = s.copy(endedAt = clock())
                forgetKeys()
                s
            }
        log("group walkie: left ${left.id}")
        return true
    }

    /**
     * The session a chunk tagged [tag] from [senderId] belongs to, or null: [senderId] must be one of its members.
     * Notes the member heard, at most once per [HEARD_STEP_MS], so the state does not move with every chunk.
     */
    fun onTalk(
        senderId: String,
        tag: Int,
    ): String? {
        val now = clock()
        synchronized(lock) {
            val s = _state.value ?: return null
            if (s.tag != tag || senderId !in s.members) return null
            val last = s.heard[senderId]
            if (last == null || now - last >= HEARD_STEP_MS) publish(s.copy(heard = s.heard + (senderId to now)))
            return s.id
        }
    }

    /** This phone's talk key for the joined session, for its chunks and its beacon; null outside a session. */
    fun ownKey(): TalkKey? = synchronized(lock) { own }

    /**
     * A member's talk key from its beacon (`gcall`), [stamp] the beacon's signed `sentAt` on the member's own clock: taken
     * only for the joined session ([groupId] and [sid] its own) from one of its members. Keys are ordered by their newest
     * beacon's stamp, so a recorded older beacon can neither add a key nor push a newer one out; a key a newer one has
     * outlived by [KEY_OVERLAP_MS] retires, and a retired kid is never taken again in the session. False when refused.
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
            true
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
        for (gone in stale) {
            held.remove(gone)
            floors.remove(senderId to gone.key.kid)
            retired.getOrPut(senderId) { HashSet() } += gone.key.kid
            gone.key.wipe()
        }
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
     * Whether a group frame's chunk ([b], [q] of the session tagged [tag]) from [senderId] under [kid], signed [sentAt] on
     * the speaker's clock, plays: the session it belongs to, or null. Beside [onTalk]'s rule, the key must be held and the
     * chunk new under it: a burst older than the newest taken, or a chunk taken already, is a replay (anyone in range can
     * air a recorded frame again once the mesh's dedup window has passed), and so is one stamped more than
     * [BEACON_SLACK_MS] before the first beacon this session took its key from. No restart allowance: a speaker that joins
     * again mints a new key.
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
            val last = s.heard[senderId]
            if (last == null || now - last >= HEARD_STEP_MS) publish(s.copy(heard = s.heard + (senderId to now)))
            return s.id
        }
    }

    /**
     * The joined session's members as the group now holds them: one no longer among [members] (left the group, or
     * blocked) is dropped, and every key of theirs with it. Their kids retire, so a join soon after, which brings the
     * retired kids back, never takes one of those keys again from a recorded beacon without its floor.
     */
    fun keepMembers(members: List<String>) =
        synchronized(lock) {
            val s = _state.value ?: return@synchronized
            val kept = s.members.filter { it in members }
            if (kept.size == s.members.size) return@synchronized
            for (gone in s.members - kept.toSet()) {
                keys.remove(gone)?.forEach { held ->
                    retired.getOrPut(gone) { HashSet() } += held.key.kid
                    held.key.wipe()
                }
                floors.keys.removeAll { it.first == gone }
            }
            publish(s.copy(members = kept, heard = s.heard.filterKeys { it in kept }))
        }

    // Under [lock]: every key held, zeroed; the floors and retired kids kept aside for a join soon after.
    private fun forgetKeys() {
        own?.wipe()
        own = null
        keys.values.forEach { held -> held.forEach { it.key.wipe() } }
        keys.clear()
        keptFloors = HashMap(floors)
        keptRetired = retired.mapValues { (_, kids) -> kids.toSet() }
        keptAt = clock()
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
         * at most. A speaker whose clock is further off is not heard, and the stale-drop count shows it.
         */
        const val FRESH_MS = 60_000L

        /**
         * How long a session's floors and retired kids outlive leaving it: as long as a frame heard in it can still pass
         * the freshness check. Heard live, its stamp was at most [FRESH_MS] ahead of this phone's clock, so it is stale
         * [FRESH_MS] after that.
         */
        const val KEEP_AFTER_LEAVE_MS = 2 * FRESH_MS
        private val random = SecureRandom()

        /** A fresh talk key: 32 random bytes, named by 4 more. */
        fun freshKey(): TalkKey = TalkKey(random.nextInt(), ByteArray(KEY_BYTES).also(random::nextBytes))
    }
}

/**
 * Bursts from a group session's several speakers put in one numbering, in the order each burst's first chunk came, so
 * one [TalkQueue] plays them one after another as they arrived. A speaker's bursts keep their own order: a burst whose
 * number is at or below one already numbered for that speaker is late, and dropped, unless the speaker has been quiet
 * for [restartMs] (a phone that left and joined again counts from 0). Remembers each speaker's latest [keep] bursts on
 * its own, so one member opening burst after burst forgets only its own and never another's playing one. Pure and not
 * thread-safe (`GroupCallManagerTest`).
 */
class SpeakerBursts(
    private val keep: Int = KEEP,
    private val restartMs: Long = RESTART_MS,
) {
    private class Speaker(
        var newest: Int,
        var lastAt: Long,
    ) {
        // Burst number to local number, oldest first.
        val numbers = LinkedHashMap<Int, Int>()
    }

    private val speakers = HashMap<Int, String>()
    private val bySpeaker = HashMap<String, Speaker>()
    private var next = 0

    /** The local number of [speaker]'s burst [b], arriving at [at]; null when it is late. */
    fun number(
        speaker: String,
        b: Int,
        at: Long,
    ): Int? {
        val known = bySpeaker[speaker]
        known?.numbers?.get(b)?.let { local ->
            known.lastAt = at
            return local
        }
        if (known != null && b <= known.newest && at - known.lastAt < restartMs) return null
        val local = next++
        val s = known ?: Speaker(b, at).also { bySpeaker[speaker] = it }
        s.newest = b
        s.lastAt = at
        s.numbers[b] = local
        speakers[local] = speaker
        while (s.numbers.size > keep) {
            val oldest = s.numbers.entries.first()
            s.numbers.remove(oldest.key)
            speakers.remove(oldest.value)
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
    }
}
