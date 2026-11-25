package app.getknit.knit.call

import app.getknit.knit.mesh.protocol.FrameId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
) {
    private val lock = Any()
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
