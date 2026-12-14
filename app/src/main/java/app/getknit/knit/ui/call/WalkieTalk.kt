package app.getknit.knit.ui.call

import app.getknit.knit.call.CallManager
import app.getknit.knit.call.CallPhase
import app.getknit.knit.call.CallState
import app.getknit.knit.call.GroupCallManager
import app.getknit.knit.call.GroupCallState
import app.getknit.knit.call.GroupRelayGap
import app.getknit.knit.call.HeardLedger
import app.getknit.knit.call.HeldTime
import app.getknit.knit.call.OpusPackets
import app.getknit.knit.call.SpeakerBursts
import app.getknit.knit.call.TalkChunk
import app.getknit.knit.call.TalkChunker
import app.getknit.knit.call.TalkCue
import app.getknit.knit.call.TalkIn
import app.getknit.knit.call.TalkLink
import app.getknit.knit.call.TalkQueue
import app.getknit.knit.call.TalkReport
import app.getknit.knit.call.TalkRoute
import app.getknit.knit.call.TalkWire
import app.getknit.knit.call.VoxPolicy
import app.getknit.knit.call.VoxSensitivity
import app.getknit.knit.call.WalkieMeter
import app.getknit.knit.call.WalkiePolicy
import app.getknit.knit.call.WalkieStats
import app.getknit.knit.call.WalkieTranscriber
import app.getknit.knit.call.fieldEvent
import app.getknit.knit.fieldlog.FieldEvent
import app.getknit.knit.fieldlog.FieldRecorder
import app.getknit.knit.fieldlog.TalkDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/** Where the talk button stands; [Idle.note] is what the last press came to. */
internal sealed interface Talk {
    data class Idle(
        val note: Note? = null,
    ) : Talk

    /** Hands-free is armed (C-3.11-11) and nothing is being said: the next voice opens a burst; [note] as [Idle]'s. */
    data class Listening(
        val note: Note? = null,
    ) : Talk

    data class Recording(
        val elapsedMs: Long,
        val level: Float,
    ) : Talk

    /** The burst has stopped recording and goes out; [cue] says how it stopped, felt and heard on this phone. */
    data class Sending(
        val cue: TalkCue = TalkCue.RELEASED,
    ) : Talk

    data object Hearing : Talk

    /** [CAPPED] is [SENT] for a burst that ran to [WalkiePolicy.MAX_BURST_MS] with the button still held. */
    enum class Note { SENT, CAPPED, TOO_SHORT, NO_MIC, NOT_SENT, NO_LINK }
}

/** The mesh as a walkie call sees its peer (§3.11): the link a chunk would take, and the call's hold on a Wi-Fi Aware one. */
internal interface TalkLinks {
    /** [TalkLink] to [peerId], as it changes; [peerTicketed] is whether its walkie signal said it holds a cast ticket. */
    fun linkTo(
        peerId: String,
        peerTicketed: () -> Boolean,
    ): Flow<TalkLink>

    /**
     * Holds the Wi-Fi Aware link to [peerId] open, or raises one, for a while — and a direct link where the radios have
     * no path (C-3.11-8); false when none will come now.
     */
    fun raise(peerId: String): Boolean

    /**
     * The way a chunk to [peerId] goes now, by the links `MeshManager.sendCallTalk` sends on: a peer heard through a
     * link lately gets its chunks flooded through the links there are, and one with no radio path at all gets them cast
     * through a relay when one carries them ([peerTicketed] as for [linkTo]), as does a linked peer whose link fades, and
     * any peer when the session's reports said the radios lose its chunks ([castToo]), beside the radio copy.
     */
    fun pathTo(
        peerId: String,
        peerTicketed: Boolean,
        castToo: Boolean = false,
    ): TalkPath

    /**
     * Whether this phone would cast group [groupId]'s call frames now, for a member no radio reaches (ADR 2026-12.f92p):
     * group casts on, a connected spool carrying the group's scope, no re-mint owed and a talk key no leaver holds.
     * False where group casts are not wired.
     */
    suspend fun groupCasts(groupId: String): Boolean = false

    /**
     * Whether group [groupId]'s relays are why its members out of range hear nothing, and why (docs/VOICE_CALLS.md
     * C-3.15-21, `MeshManager.groupRelayGap`): what the call screen's notice says. Null where group casts are not wired.
     */
    suspend fun groupRelayGap(groupId: String): GroupRelayGap? = null

    /**
     * The way a group frame to [peerId] goes as [pathTo] names it, judged on the group call's own radio evidence (ADR
     * 2026-12.f92p, `MeshManager.groupRadioPath`): a member none of whose call frames came over a radio lately has no
     * radio way, whatever else of its a neighbour passed on from a spool.
     */
    fun groupPathTo(peerId: String): TalkPath = pathTo(peerId, peerTicketed = false)
}

/** The way a walkie chunk goes to the peer, as the diagnostics card names it. */
internal enum class TalkPath(
    val label: String,
) {
    WIFI_AWARE("Wi-Fi Aware · direct"),
    BLUETOOTH_CODED("Bluetooth Coded · direct"),
    BLUETOOTH("Bluetooth · direct"),
    FADING("Bluetooth · fading, relay too"),

    // The contact's direct link (ADR 2026-10.a5yj): the peer's own link, though not a radio's.
    DIRECT_LINK("Direct link"),

    // The peer's reports said the radios lose chunks (C-3.11-10): each goes over them and through the relay.
    LOSSY("Radio losing chunks, relay too"),
    FLOODED("Through a neighbour · flooded"),
    SPOOL("Through the relay · cast"),

    // Cast through a relay the peer was never lately seen on (C-3.3-5): it goes out, to nobody we know of.
    CAST_UNSEEN("Relay cast · peer not seen on it"),
    NONE("No link"),
}

/**
 * The walkie session [WalkieTalk] serves: a connected 1:1 walkie call's ([group] null, its one peer in [peers], [reports]
 * its `hr`, C-3.11-10), or a group walkie session's ([GroupCallManager]: the group's other members, every burst one
 * group frame, and no reports). [id] is the call's or the session's, whose [tag] every chunk carries; [callId] is the
 * call the surfaces draw, which for a group is the join's own id ([GroupCallState.callId]), kept across a glare switch.
 */
internal data class TalkSession(
    val id: String,
    val peers: List<String>,
    val group: String? = null,
    val reports: Boolean = false,
    val degraded: Boolean = false,
    val callId: String = id,
) {
    val tag: Int get() = TalkWire.tagOf(id)

    /**
     * Who spoke burst [b]: a group's member by its [numbering] ([SpeakerBursts]), null where it is forgotten; or the 1:1
     * call's peer.
     */
    fun speakerOf(
        b: Int,
        numbering: SpeakerBursts?,
    ): String? = if (numbering != null) numbering.speakerOf(b) else peers.first()

    /** [t]'s chunk in a group's one [numbering] of its speakers' bursts, as is in a 1:1 call; null when its burst is late. */
    fun numbered(
        t: TalkIn,
        numbering: SpeakerBursts?,
    ): TalkChunk? {
        if (numbering == null) return t.chunk
        val local = numbering.number(t.speaker ?: peers.first(), t.chunk.b, t.at, t.kid) ?: return null
        return TalkChunk(b = local, q = t.chunk.q, a = t.chunk.a, e = t.chunk.e)
    }

    companion object {
        /** The session served now: a connected 1:1 walkie call's, else the group's; one call at a time, so never both. */
        fun serving(
            call: CallState?,
            group: GroupCallState?,
        ): TalkSession? =
            call?.takeIf { it.walkie && it.phase == CallPhase.Connected }?.let {
                TalkSession(it.id, listOf(it.peerId), reports = it.peerReportsHeard, degraded = it.degraded)
            } ?: group?.let { TalkSession(it.id, it.members, group = it.groupId, callId = it.callId) }
    }
}

/**
 * The walkie-talkie's half of a call (docs/VOICE_CALLS.md §3.11, ADR 2026-10.79yb): while [CallManager]'s call is a
 * connected walkie session, a held button streams a burst to the peer as it is spoken — a chunk of Opus packets every
 * [WalkiePolicy.CHUNK_MS] ([TalkWire]), each a sealed `talk` frame nobody custodies — and the peer's bursts play as their chunks
 * land, put back in order by [TalkQueue]. Nothing is stored and nothing reaches a thread: a chunk that is lost is
 * skipped.
 *
 * Half duplex at this end: talking holds whatever is playing, and what arrives meanwhile plays after the release.
 *
 * Hands-free (C-3.11-11, [setHandsFree]), the microphone stays open for the session and the recorder's gate opens a
 * burst on the voice and ends it on a silence; each goes out exactly as a pressed one. It is armed per call, never
 * carried into the next. While the peer's burst plays, and [VoxPolicy.ECHO_GUARD_MS] after, the gate stays shut: the
 * loudspeaker is not the user. A press still talks, and a press during a hands-free burst takes it over.
 *
 * Lives as long as the process (a Koin single, started with the call surfaces), so a session keeps talking with the call
 * screen off; `CallService` holds the microphone's foreground state meanwhile.
 *
 * [transcript], where wired, writes each burst heard out as text (C-3.11-9): this loop tells it where a burst begins and
 * ends, and the player's tap hands it the audio between. Each burst spoken goes the same way from the recorder's tap,
 * opened at the press and ended at the release, so the sender's line shows what the model makes of the voice before
 * Opus.
 *
 * Each burst each way, and each session's totals as it ends, go into the field log ([field], ADR 2026-10.a239's
 * amendment): counts, times and the way to the peer, never a sound.
 *
 * **A group walkie session** ([groups], ADR 2026-11.ry36) is served the same way: each chunk is one
 * group frame every member in range opens ([groupSend]), this phone's talk key is beaconed while it is joined
 * ([beacon]), and the members' bursts play one after another in the order each began to arrive ([SpeakerBursts]);
 * [speaking] names whose plays. It takes no reports, and its transcript names each line's speaker.
 */
@Suppress("LargeClass") // one walkie session's pipeline, 1:1 or group: link, record, send, play, transcript, screen state
internal class WalkieTalk(
    private val calls: CallManager,
    private val recorder: TalkRecorder,
    private val player: TalkPlayer,
    // `MeshManager.sendCallTalk`: one chunk's plaintext sealed into a `talk` frame of the bytes returned; null when
    // nothing could be sealed. The first flag is the peer's cast ticket, from its walkie signal (§2.7); the second casts
    // it beside the radios, because the peer's reports said they lose chunks (C-3.11-10).
    private val send: suspend (peerId: String, chunk: ByteArray, peerTicketed: Boolean, castToo: Boolean) -> Int?,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val log: (String) -> Unit = {},
    private val links: TalkLinks? = null,
    // Whether a headset has the call's audio now (§3.13): a burst is then spoken into its microphone.
    private val headset: () -> Boolean = { false },
    private val transcript: WalkieTranscriber? = null,
    private val field: FieldRecorder = FieldRecorder.NONE,
    // How a burst spoken ended (C-3.11-5), as a tone on this phone; the call screen adds the haptic. Called with the
    // microphone already stopped, so the tone is never part of the burst, and never while hands-free listens on.
    private val cue: (TalkCue) -> Unit = {},
    // The Calls screen's "Hands-free sensitivity" (C-3.11-11), read at every frame the armed microphone hears.
    private val sensitivity: () -> VoxSensitivity = { VoxSensitivity.DEFAULT },
    // The group walkie's session, where this build runs one (the group mesh call's Phase 1).
    private val groups: GroupCallManager? = null,
    // A group session's chunk as one group frame (`gtalk`, `MeshManager.sendGroupTalk`) under this phone's talk key, for
    // every member in range at once: the frame's bytes, or null when no link took it.
    private val groupSend: suspend (sid: String, chunk: ByteArray) -> Int? = { _, _ -> null },
    // This phone's talk key, beaconed to the group (`gcall`, `MeshManager.sendGroupTalkKey`) on joining and every
    // [GROUP_BEACON_MS] while joined, so a member who joins later can open its chunks.
    private val beacon: suspend (groupId: String, sid: String) -> Boolean = { _, _ -> false },
) {
    private val _talk = MutableStateFlow<Talk>(Talk.Idle())
    val talk: StateFlow<Talk> = _talk.asStateFlow()

    // For the debug bridge: bursts this phone sent and played, chunks out and in, and chunks skipped as never come.
    // Process-lifetime totals; the card's per-session counts are the meter's.
    val sent = AtomicInteger()
    val heard = AtomicInteger()
    val chunksOut = AtomicInteger()
    val chunksIn = AtomicInteger()
    val lost = AtomicInteger()

    // The session's numbers for the diagnostics card ([stats]).
    private val meter = WalkieMeter()

    // The transcript this session writes to (C-3.11-9); a group session's lines each name their speaker (ADR 2026-11.ry36).
    @Volatile
    private var tx: WalkieTranscriber? = transcript

    private val _speaking = MutableStateFlow<String?>(null)

    /** Who spoke the burst playing now, in a 1:1 or a group session; null while none plays. */
    val speaking: StateFlow<String?> = _speaking.asStateFlow()

    // Whether the Wi-Fi Aware link to the walkie call's peer is held now (`TalkLinks.raise`).
    @Volatile
    private var holding = false

    // Whether this group session's frames are cast for the members no radio reaches (ADR 2026-12.f92p), as [linking]
    // last looked; false in a 1:1 call.
    @Volatile
    private var groupCasting = false

    // The session's verdict on its radio path, from the peer's reports (C-3.11-10); null when the peer sends none.
    @Volatile
    private var route: TalkRoute? = null

    // Whether chunks going out now go through a relay beside the radios at the session's own word.
    private fun castToo(): Boolean = route?.castToo == true

    /**
     * The burst being spoken: number [burst], the recorder's [take] of it (its packets on their way to [streamer], and
     * whether its end sends or drops it), and whether a press took a hands-free one over ([adopted]).
     */
    private class Outgoing(
        val burst: Int,
        val take: TalkRecorder.Burst,
    ) {
        lateinit var ticker: Job
        lateinit var streamer: Deferred<Talk.Note>
        var adopted = false

        val vox: Boolean get() = take.vox
    }

    // The recorder is single-threaded; every press, release and cancel takes this.
    private val lock = Mutex()
    private var outgoing: Outgoing? = null

    // This session's next burst number.
    private var burst = 0

    @Volatile
    private var lastActivity = 0L

    private val _handsFree = MutableStateFlow(false)

    /** Whether hands-free is armed in this session (C-3.11-11); off at the start of every call. */
    val handsFree: StateFlow<Boolean> = _handsFree.asStateFlow()

    // Arming and disarming take this, apart from the talk lock, which a hands-free burst takes from the capture thread.
    private val armLock = Mutex()

    // Whether this phone's talking holds the player, and whether the peer's burst is open in it and when one last
    // played out: the armed gate's guard against the loudspeaker (VoxPolicy.ECHO_GUARD_MS).
    @Volatile
    private var talking = false

    // When this phone held its talk button: a group burst's lag leaves that time out (TalkQueue).
    private val heldTime = HeldTime()

    @Volatile
    private var playing = false

    @Volatile
    private var playedOutAt = 0L

    // The armed microphone's way back here; the recorder calls it on the capture thread.
    private val monitor =
        object : TalkRecorder.Monitor {
            override fun headset(): Boolean = this@WalkieTalk.headset()

            override fun sensitivity(): VoxSensitivity = this@WalkieTalk.sensitivity()

            override fun hearing(): Boolean = !talking && (playing || clock() - playedOutAt < VoxPolicy.ECHO_GUARD_MS)

            override fun commit(burst: TalkRecorder.Burst): TalkRecorder.Take = this@WalkieTalk.commit(burst)

            override fun lost() {
                scope.launch {
                    log("walkie: hands-free microphone lost; disarmed")
                    armLock.withLock { _handsFree.value = false }
                    lock.withLock { if (outgoing == null && _talk.value is Talk.Listening) _talk.value = Talk.Idle(Talk.Note.NO_MIC) }
                }
            }
        }

    private val _link = MutableStateFlow<TalkLink?>(null)

    /** Where a chunk to the walkie call's peer would go now; null outside a walkie call. */
    val link: StateFlow<TalkLink?> = _link.asStateFlow()

    /**
     * Why the group session's relays reach none of its members out of range, for the call screen's notice
     * (docs/VOICE_CALLS.md C-3.15-21); null when they do, when every member is in range, and outside a group session.
     * Cold: it looks only while the call screen collects it ([groupRelayGaps]).
     */
    val relayGap: Flow<GroupRelayGap?> = groupRelayGaps(links, groups?.state)

    fun start() {
        scope.launch {
            combine(calls.state, groups?.state ?: flowOf(null)) { call, group -> TalkSession.serving(call, group) }
                .distinctUntilChanged { a, b -> a?.id == b?.id }
                .collectLatest { session ->
                    if (session != null) session(session) else idle()
                }
        }
        scope.launch {
            calls.state
                .map { it?.takeIf { s -> s.walkie && s.phase != CallPhase.Ended } }
                .distinctUntilChanged { a, b -> a?.id == b?.id }
                .collectLatest { call ->
                    if (call != null) {
                        linking(call)
                    } else if (groups?.state?.value == null) {
                        _link.value = null
                    }
                }
        }
        groups?.let { g ->
            scope.launch {
                g.state
                    .distinctUntilChanged { a, b -> a?.id == b?.id }
                    .collectLatest { group ->
                        if (group != null) {
                            linking(group)
                        } else if (calls.state.value?.walkie != true) {
                            _link.value = null
                        }
                    }
            }
        }
    }

    private fun current(): TalkSession? = TalkSession.serving(calls.state.value, groups?.state?.value)

    /** Whether a walkie session, 1:1 or group, is connected now: where a hardware PTT press talks (GitHub #71). */
    fun serving(): Boolean = current() != null

    /**
     * From the ring to the hang-up of a walkie call: track the link to its peer, and keep holding a Wi-Fi Aware one
     * ([WalkiePolicy.LINK_ASK_MS]), which the radio would otherwise close between bursts. Bluetooth can take minutes to
     * link two phones that Wi-Fi Aware already sees, and with no link at all a chunk goes nowhere. Where the radios have
     * no path, the same ask raises and holds a contact's direct link (C-3.11-8).
     */
    private suspend fun linking(call: CallState) {
        val mesh = links ?: return
        coroutineScope {
            launch { mesh.linkTo(call.peerId) { peerTicketed() }.collect { _link.value = it } }
            var armed: Boolean? = null
            while (true) {
                val now = mesh.raise(call.peerId)
                if (now != armed) log("walkie: a link to ${call.peerId} ${if (now) "held or asked for" else "not available now"}")
                armed = now
                holding = now
                delay(WalkiePolicy.LINK_ASK_MS)
            }
        }
    }

    /**
     * A group session's link: the best one the chunk of any member in the call would take ([pathMembers]). It holds none
     * (C-3.15-15): a group chunk is one frame broadcast over the radios, each member's taking Bluetooth wherever a
     * Bluetooth link holds it and never a direct link (`MeshManager.sendGroupTalk`), so a held Wi-Fi Aware link carried
     * nothing and its window's teardown and re-raise only took airtime from the Bluetooth links the chunks rode (#362).
     */
    private suspend fun linking(group: GroupCallState) {
        val mesh = links ?: return
        holding = false
        val connected = groups?.state?.map { it?.connected.orEmpty() } ?: flowOf(group.connected)
        groupLinks(mesh, group, connected) { groupCasting = it }.collect { _link.value = it }
    }

    /** The session's numbers now, for the call screen's diagnostics card; read once a second while it shows. */
    fun stats(): WalkieStats = meter.snapshot().copy(path = current()?.let { label(pathOf(it)) })

    // Whether the walkie call's peer said it holds a cast ticket (§2.7): then a relay that sells casts carries ours. A
    // group session's members say nothing of theirs.
    private fun peerTicketed(): Boolean =
        groups?.state?.value == null &&
            calls.state.value
                ?.takeIf { it.walkie }
                ?.peerCastTicketed == true

    // The way [call]'s chunks go now: the 1:1 peer's, or a group's best way to any member in the call ([pathMembers],
    // [groupPath]), as a group frame goes over the radios alone.
    private fun pathOf(call: TalkSession): TalkPath? {
        val mesh = links ?: return null
        if (call.group == null) return mesh.pathTo(call.peers.first(), peerTicketed(), castToo())
        val group = groups?.state?.value
        val inCall = group?.inCall.orEmpty()
        val counted = pathMembers(call.peers, group?.connected.orEmpty())
        return groupPath(counted.map { mesh.groupPathTo(it) }, groupCasting, counted.map { it in inCall })
    }

    // A way as the card and the log name it ("Wi-Fi Aware · direct · held"), with whether the call holds that link.
    private fun label(path: TalkPath?): String? = path?.let { it.label + if (holding && it == TalkPath.WIFI_AWARE) " · held" else "" }

    /**
     * Starts a burst; false when no walkie session is connected, or the microphone would not open. During a hands-free
     * burst, the press takes it over (C-3.11-11): it then ends on the lift, not on a silence.
     */
    suspend fun press(): Boolean =
        lock.withLock {
            outgoing?.let { o ->
                if (!o.vox || o.adopted || !recorder.adopt(o.take)) return@withLock false
                o.adopted = true
                log("walkie: a press took hands-free burst ${o.burst} over")
                return@withLock true
            }
            val call = current() ?: return@withLock false
            // Half duplex: what plays waits for the release.
            hold(true)
            val b = burst
            // Open before the microphone, whose first read comes on its own thread.
            tx?.begin(b, mine = true)
            val take = recorder.start(headset())
            if (take == null) {
                tx?.abandon(mine = true)
                hold(false)
                _talk.value = rest(Talk.Note.NO_MIC)
                return@withLock false
            }
            burst++
            begin(call, b, take)
            true
        }

    /**
     * Arms the microphone for hands-free bursts in the connected walkie session [callId] (C-3.11-11), or disarms it; false
     * when it would not arm: no such session (a tap from a call that has ended never arms the next), a burst holding the
     * microphone, or a microphone that would not open.
     */
    suspend fun setHandsFree(
        on: Boolean,
        callId: String?,
    ): Boolean {
        if (!on) {
            disarm()
            return true
        }
        val armed =
            armLock.withLock {
                if (_handsFree.value) return@withLock true
                if (current()?.callId != callId) {
                    return@withLock false
                }
                // Not while a burst holds the microphone: the press, and its loop, come first.
                if (lock.withLock { outgoing != null || !recorder.monitor(monitor) }) return@withLock false
                _handsFree.value = true
                log("walkie: hands-free armed at ${sensitivity().name.lowercase()} sensitivity")
                true
            }
        lock.withLock {
            val now = _talk.value
            if (outgoing == null && now is Talk.Idle) _talk.value = if (armed) Talk.Listening(now.note) else Talk.Idle(Talk.Note.NO_MIC)
        }
        return armed
    }

    private suspend fun disarm() {
        armLock.withLock {
            recorder.unmonitor()
            if (_handsFree.value) log("walkie: hands-free disarmed")
            _handsFree.value = false
        }
        lock.withLock {
            val now = _talk.value
            if (outgoing == null && now is Talk.Listening) _talk.value = Talk.Idle(now.note)
        }
    }

    /**
     * The recorder's gate found a hands-free burst speech enough to send (C-3.11-11). On the capture thread, so it never
     * waits: a press or a release under way, or the burst before this one still ending, asks it to ask again.
     */
    private fun commit(take: TalkRecorder.Burst): TalkRecorder.Take {
        if (!lock.tryLock()) return TalkRecorder.Take.LATER
        try {
            if (!_handsFree.value) return TalkRecorder.Take.REFUSED
            val call = current() ?: return TalkRecorder.Take.REFUSED
            if (outgoing != null) return TalkRecorder.Take.LATER
            hold(true)
            val b = burst++
            // Open before the recorder hands the held audio to the tap, right after this returns.
            tx?.begin(b, mine = true)
            val o = begin(call, b, take)
            scope.launch {
                take.ended.await()
                release(TalkCue.VOX, only = o)
            }
            return TalkRecorder.Take.ACCEPTED
        } finally {
            lock.unlock()
        }
    }

    // A burst [take] numbered [b] begins streaming to [call]'s peers; under the talk lock, without waiting.
    private fun begin(
        call: TalkSession,
        b: Int,
        take: TalkRecorder.Burst,
    ): Outgoing {
        lastActivity = clock()
        val o = Outgoing(b, take)
        o.streamer = scope.async(Dispatchers.Default) { stream(call, b, take.packets, take.ended, take.vox) }
        o.ticker = scope.launch { tick(o) }
        outgoing = o
        return o
    }

    // The burst's time and level for the screen; a pressed burst, or one a press took over, is stopped at its limit.
    private suspend fun tick(o: Outgoing) {
        while (true) {
            val elapsed = recorder.elapsedMs()
            // A hands-free burst rolls over at its limit in the recorder, with nothing lost.
            if (elapsed >= WalkiePolicy.MAX_BURST_MS && (!o.vox || o.adopted)) {
                scope.launch { release(TalkCue.CAPPED, only = o) }
                break
            }
            _talk.value = Talk.Recording(elapsed, recorder.amplitude())
            delay(TICK_MS)
        }
    }

    /**
     * Ends the burst: its last chunk goes out, unless it ended before its first did. [how] is the user letting go, or the
     * burst reaching [WalkiePolicy.MAX_BURST_MS] while the button is still held. A lift never ends a hands-free burst no
     * press took over: the voice does.
     */
    suspend fun release(how: TalkCue = TalkCue.RELEASED) = release(how, only = null)

    private suspend fun release(
        how: TalkCue,
        only: Outgoing?,
    ) {
        val o =
            lock.withLock {
                val o = outgoing ?: return
                if (only != null && o !== only) return
                if (only == null && o.vox && !o.adopted) return
                outgoing = null
                o.ticker.cancel()
                _talk.value = Talk.Sending(how)
                // Joins the drain, so every byte recorded has reached the streamer before its channel closes.
                recorder.stop(o.take)
                // Every sample spoken has been through the tap: sent or not, the model hears it.
                tx?.end(o.burst, mine = true)
                o
            }
        // After the stop: the microphone never takes the tone into the burst, and an armed one is still open.
        if (!recorder.monitoring) {
            runCatching { cue(how) }.onFailure { log("walkie: cue $how not played: ${it.javaClass.simpleName}") }
        }
        val note = o.streamer.await()
        settle(if (how == TalkCue.CAPPED && note == Talk.Note.SENT) Talk.Note.CAPPED else note)
    }

    /** Drops the burst being spoken; a peer already hearing it is told it ended. Never a hands-free one no press took. */
    suspend fun cancel() = drop(force = false)

    private suspend fun drop(force: Boolean) {
        val o =
            lock.withLock {
                val o = outgoing ?: return@withLock null
                if (!force && o.vox && !o.adopted) return@withLock null
                outgoing = null
                o.ticker.cancel()
                recorder.cancel(o.take)
                tx?.abandon(mine = true)
                o
            }
        if (o != null) {
            o.streamer.await()
            settle(null)
        } else {
            lock.withLock { if (outgoing == null) _talk.value = rest() }
        }
    }

    // A burst is out: unless the next began meanwhile (a hands-free one rolls over at once), the player goes on.
    private suspend fun settle(note: Talk.Note?) {
        lock.withLock {
            lastActivity = clock()
            if (outgoing != null) return
            hold(false)
            _talk.value = rest(note)
        }
    }

    // The button at rest, armed or not.
    private fun rest(note: Talk.Note? = null): Talk = if (_handsFree.value) Talk.Listening(note) else Talk.Idle(note)

    // Talking holds the player, and the meter's reckoning of what it has left to play with it, and a group's lag limit
    // leaves the held time out ([heldTime]): what came meanwhile plays after the release.
    private fun hold(on: Boolean) {
        talking = on
        player.hold(on)
        val now = clock()
        meter.held(on, now)
        heldTime.hold(on, now)
    }

    private suspend fun idle() {
        disarm()
        drop(force = true)
        _talk.value = Talk.Idle()
        _speaking.value = null
    }

    /**
     * One burst out: packets as the encoder makes them, a chunk each time [WalkiePolicy.CHUNK_MS] of audio is in hand,
     * and the rest with the end mark. Ended before its first chunk, it was a slipped thumb, and nothing goes at all.
     */
    private suspend fun stream(
        call: TalkSession,
        b: Int,
        packets: ReceiveChannel<ByteArray>,
        kept: Deferred<Boolean>,
        vox: Boolean,
    ): Talk.Note {
        val chunker = TalkChunker()
        val tag = call.tag
        var q = 0
        var delivered = 0
        var bytesOut = 0
        var over = 0
        // For the burst's log line: when each chunk was cut and when its send returned, from the press.
        val began = clock()
        val timings = mutableListOf<String>()
        meter.burstOut()

        suspend fun out(
            audio: ByteArray,
            end: Boolean,
        ) {
            val cut = clock() - began
            val chunk = TalkWire.encode(tag, TalkChunk(b = b, q = q++, a = audio, e = end))
            bytesOut += chunk.size
            over += OpusPackets.overrun(audio)
            // No link at this instant (a held link coming round again, say) is worth a moment's wait; the chunks
            // behind it queue meanwhile and go in order. A group's chunk waits only while no member took it: one
            // member out of reach must not hold the rest back.
            var frame: Int? = null
            for (attempt in 0 until SEND_TRIES) {
                frame = sendToAll(call, chunk)
                if (frame != null || attempt == SEND_TRIES - 1) break
                delay(SEND_RETRY_MS)
            }
            if (frame != null) {
                delivered++
                chunksOut.incrementAndGet()
            }
            val handed = clock() - began
            meter.chunkOut(audio, frame, handed - cut)
            timings += "$cut>$handed"
        }
        for (packet in packets) chunker.add(packet)?.let { out(it, end = false) }
        val keep = kept.await()
        if (q == 0) return Talk.Note.TOO_SHORT
        out(if (keep) chunker.flush() else ByteArray(0), end = true)
        awaitReport(b, chunks = q, delivered = delivered)
        val path = pathOf(call)
        recordOut(path, chunks = q, audioMs = chunker.totalMs, sent = delivered)
        log(
            "walkie: ${burstWord(vox)} $b of ${chunker.totalMs}ms to ${call.peers.joinToString(",")} in $q chunks " +
                "($bytesOut B before the seal, $over B over size), $delivered sealed, " +
                "via ${label(path) ?: "?"}; " +
                "cut>sent ms ${timings.joinToString(
                    " ",
                )}",
        )
        if (delivered == 0) return if (_link.value == TalkLink.NONE) Talk.Note.NO_LINK else Talk.Note.NOT_SENT
        sent.incrementAndGet()
        meter.burstSent()
        return Talk.Note.SENT
    }

    // One chunk to every peer of [call]: the frame bytes that left in all, or null when no peer's send took it.
    private suspend fun sendToAll(
        call: TalkSession,
        chunk: ByteArray,
    ): Int? {
        // A group's chunk is one group frame every member in range opens.
        if (call.group != null) return groupSend(call.id, chunk)
        var total: Int? = null
        for (peer in call.peers) {
            val frame = send(peer, chunk, peerTicketed(), castToo()) ?: continue
            total = (total ?: 0) + frame
        }
        return total
    }

    // A burst's log name: a hands-free one says so (C-3.11-11).
    private fun burstWord(vox: Boolean): String = if (vox) "hands-free burst" else "burst"

    // Burst [b] is judged by the peer's report of it, or its absence (C-3.11-10); a burst nothing took has nothing to judge.
    private fun awaitReport(
        b: Int,
        chunks: Int,
        delivered: Int,
    ) {
        if (delivered > 0) route?.sent(b, chunks, at = clock())
    }

    /** A burst out's field-log line: its chunks, those a link took, and the [path] its chunks took as it ended. */
    private fun recordOut(
        path: TalkPath?,
        chunks: Int,
        audioMs: Long,
        sent: Int,
    ) {
        field.record(
            FieldEvent.Talk(
                TalkDirection.OUT,
                chunks = chunks,
                audioMs = audioMs,
                sent = sent,
                path = path,
                held = holding && path == TalkPath.WIFI_AWARE,
            ),
        )
    }

    /** One connected session with [call]'s peers: play what they stream, hang up when it goes quiet. */
    private suspend fun session(call: TalkSession) {
        // Hands-free is armed per call (C-3.11-11), never carried into the next.
        disarm()
        burst = 0
        lastActivity = clock()
        meter.reset()
        transcript?.reset()
        tx = transcript
        // C-3.11-10: reports go only to a peer that said it reads them, and only its reports judge our path.
        val reports = call.reports && call.group == null
        route = if (reports) TalkRoute(judged = meter::judged) else null
        val ledger = if (reports) HeardLedger() else null
        val with = call.group?.let { "group $it (${call.peers.size} members)" } ?: call.peers.single()
        log("walkie: session ${call.id} with $with${if (call.degraded) " (degraded from a live call)" else ""}")
        try {
            coroutineScope {
                launch { hangUpWhenIdle(call) }
                call.group?.let { group ->
                    // Each key this join mints (the join, a roster change) beaconed at once; the key's id is the signal.
                    val kids = groups?.state?.map { it?.takeIf { g -> g.id == call.id }?.kid } ?: flowOf(null)
                    launch { beaconing(group, call.id, kids, beacon, log) }
                }
                if (ledger != null) launch { reporting(call, ledger) }
                hear(call, ledger)
            }
        } finally {
            route = null
            field.record(meter.snapshot().fieldEvent())
            // The model's native heap goes with the call, not two idle minutes later.
            transcript?.release()
        }
    }

    /** Plays the peer's bursts as their chunks land, in order, until the session ends. */
    @Suppress("CyclomaticComplexMethod") // one loop over every way a chunk can land: first, in order, late, last
    private suspend fun hear(
        call: TalkSession,
        ledger: HeardLedger?,
    ) = coroutineScope {
        val inbox = calls.talk.filter { it.callId == call.id }.produceIn(this)
        // A group's playback never falls more than GROUP_MAX_LAG_MS behind (a 1:1 session's keeps every burst).
        val queue = TalkQueue(maxLagMs = WalkiePolicy.GROUP_MAX_LAG_MS.takeIf { call.group != null }, held = heldTime)
        // A group's speakers' bursts in one numbering, in the order each began to arrive; a 1:1 session's keep their own.
        val numbering = if (call.group != null) SpeakerBursts() else null
        var skipped = 0
        var cutShort = 0
        var dropped = 0
        // Per burst, for its log line: when each chunk came, the chunks skipped, and when the burst began to play.
        val arrivals = mutableMapOf<Int, MutableList<Long>>()
        var burstSkipped = 0
        var playedAt = 0L

        fun take(t: TalkIn) {
            // Counted before the queue, which drops the second copy of a chunk that came both ways.
            ledger?.note(t.chunk, t.viaRelay, t.at)
            val chunk = call.numbered(t, numbering)
            if (chunk != null && queue.offer(chunk, t.at)) {
                chunksIn.incrementAndGet()
                arrivals.getOrPut(chunk.b) { mutableListOf() } += t.at
                meter.chunkIn(chunk, t.at, t.sentAt, t.frameBytes)
            }
            lastActivity = clock()
        }
        try {
            while (true) {
                when (val step = queue.poll(clock())) {
                    is TalkQueue.Step.Play -> {
                        // Skips happen only in the burst playing, so those since the last piece are this burst's.
                        val skippedNow = queue.skipped - skipped
                        skipped = queue.skipped
                        burstSkipped = if (step.first) skippedNow else burstSkipped + skippedNow
                        if (step.first) {
                            playedAt =
                                opened(step.burst, arrivals[step.burst]?.minOrNull(), call.speakerOf(step.burst, numbering))
                        }
                        meter.played(step.audio, step.first, clock())
                        withContext(Dispatchers.IO) { player.play(OpusPackets.split(step.audio), step.first, step.last) }
                        if (step.last) {
                            // Played out: the armed gate's guard runs from here.
                            playedOutAt = clock()
                            playing = false
                            _speaking.value = null
                            // Played out: every sample has been through the tap, so the burst is whole.
                            tx?.end(step.burst)
                            val speaker = numbering?.let { call.speakerOf(step.burst, it) }
                            val at = arrivals.remove(step.burst).orEmpty()
                            logHeard(step.burst, at, playedAt, burstSkipped, step.cutShort, speaker, group = numbering != null)
                            heard.incrementAndGet()
                            meter.burstHeard()
                            if (_talk.value == Talk.Hearing) _talk.value = rest()
                        }
                        lost.addAndGet(skippedNow)
                        meter.skipped(skippedNow)
                        lastActivity = clock()
                    }

                    is TalkQueue.Step.Wait -> {
                        withTimeoutOrNull(step.ms) { inbox.receive() }?.let(::take)
                    }

                    TalkQueue.Step.Idle -> {
                        take(inbox.receive())
                    }
                }
                // A burst given up on before it played anything is cut short too, with no step of its own; a group's
                // dropped for their lag are logged.
                if (queue.cutShort > cutShort) meter.cutShort(queue.cutShort - cutShort).also { cutShort = queue.cutShort }
                if (queue.dropped > dropped) log("walkie: ${queue.dropped - dropped} burst(s) dropped or cut, over the lag limit")
                dropped = queue.dropped
                // Whatever else came meanwhile goes into the queue before it is asked again.
                while (true) take(inbox.tryReceive().getOrNull() ?: break)
            }
        } finally {
            playing = false
            _speaking.value = null
            player.close()
            tx?.abandon()
            if (_talk.value == Talk.Hearing) _talk.value = rest()
        }
    }

    // Burst [b] begins to play, spoken by [speaker]: the screen, the meter and the transcript hear of it. When it began,
    // for its log line; [firstArrival] is when its first chunk came.
    private fun opened(
        b: Int,
        firstArrival: Long?,
        speaker: String?,
    ): Long {
        playing = true
        val at = clock()
        _speaking.value = speaker
        firstArrival?.let { meter.started(it, at) }
        if (_talk.value.let { it is Talk.Idle || it is Talk.Listening }) _talk.value = Talk.Hearing
        tx?.begin(b, speaker = speaker)
        return at
    }

    // One line per burst heard, in the log and the field log: when each chunk came after the first, whether its last
    // never came, and when the burst began to play; in a [group] session, who spoke it ([speaker], null once forgotten).
    @Suppress("LongParameterList") // a burst's facts, each written out
    private fun logHeard(
        b: Int,
        at: List<Long>,
        playedAt: Long,
        skipped: Int,
        cutShort: Boolean,
        speaker: String?,
        group: Boolean,
    ) {
        val first = at.minOrNull() ?: return
        val offsets = at.joinToString("/") { "${it - first}" }
        val cut = if (cutShort) ", cut short" else ""
        val from = if (group) " from ${speaker ?: "?"}" else ""
        log("walkie: heard burst $b$from: ${at.size} chunks, $skipped skipped$cut, arrivals +$offsets ms, began +${playedAt - first} ms")
        field.record(
            FieldEvent.Talk(
                TalkDirection.IN,
                chunks = at.size,
                lost = skipped,
                waitMs = playedAt - first,
                spreadMs = at.max() - first,
                speaker = speaker.takeIf { group },
            ),
        )
    }

    /**
     * C-3.11-10, both halves: each of the peer's bursts reported back to it once [ledger] says it is due, the same way a
     * chunk goes; and the peer's reports of ours (with the overdue ones) judged into [route], whose verdict the next
     * chunk out goes by.
     */
    private suspend fun reporting(
        call: TalkSession,
        ledger: HeardLedger,
    ) = coroutineScope {
        val tag = call.tag
        val peerId = call.peers.single()
        launch {
            calls.talkReports.filter { it.callId == call.id }.collect { judge(peerId) { report(it.report) } }
        }
        while (true) {
            for (report in ledger.due(clock())) report(peerId, tag, report)
            judge(peerId) { expire(clock()) }
            delay(REPORT_TICK_MS)
        }
    }

    // One report of the peer's burst, sent as its chunks came; lost like a chunk when nothing carries it.
    private suspend fun report(
        peerId: String,
        tag: Int,
        report: TalkReport,
    ) {
        val _ = send(peerId, TalkWire.encodeReport(tag, report), peerTicketed(), castToo())
        log("walkie: reported burst ${report.b}: ${report.radio} its own way (radios or direct link), ${report.relay} through the relay")
    }

    // Applies [step] to the session's route, and logs a change of its verdict.
    private inline fun judge(
        peerId: String,
        step: TalkRoute.() -> Unit,
    ) {
        val r = route ?: return
        val before = r.castToo
        r.step()
        if (r.castToo == before) return
        val verdict =
            if (r.castToo) "radios losing chunks to $peerId; casting through the relay too" else "radios whole to $peerId again; radio only"
        log("walkie: $verdict")
    }

    // A group session's talk key, beaconed from the join until the session ends.
    private suspend fun hangUpWhenIdle(call: TalkSession) {
        while (true) {
            val left = lastActivity + WalkiePolicy.IDLE_END_MS - clock()
            if (left <= 0) {
                log("walkie: no burst either way for ${WalkiePolicy.IDLE_END_MS / MS_PER_MIN} min; hanging up")
                if (call.group != null) groups?.leave() else calls.hangUp()
                return
            }
            delay(left)
        }
    }

    private companion object {
        const val TICK_MS = 60L

        // A chunk that finds no link tries again this often, this many times: 2.5 s, past a held Wi-Fi Aware link's
        // recycle (about 1.9 s from its window's teardown to the next link-up, device-measured).
        const val SEND_RETRY_MS = 250L
        const val SEND_TRIES = 11

        // How often the session looks for reports due out and reports overdue in (C-3.11-10).
        const val REPORT_TICK_MS = 250L
        const val MS_PER_MIN = 60_000L

        // Wi-Fi Aware links a group session holds at once: all `NanLinkHolds` keeps.
        const val MAX_HELD = 2
    }
}

// How often a group session beacons its talk key.
private const val GROUP_BEACON_MS = 20_000L

// A new key's second beacon, this soon after its first: a HERE that minted an epoch races its seed's DMs, so its first
// copies may not open yet (the crypto design pass of 2026-11-26).
private const val GROUP_BEACON_AGAIN_MS = 4_000L

// How often a group session looks again at whether its frames would be cast (ADR 2026-12.f92p), for its link label.
private const val GROUP_CAST_LOOK_MS = 5_000L

/**
 * A group session's way to its members (ADR 2026-11.ry36): the best of [paths], each a member's as a 1:1 chunk would go
 * ([TalkLinks.pathTo]), read as a group frame goes ([groupMemberPath]) — over the radios, one relay hop, and through a
 * relay as a cast where [casts] (ADR 2026-12.f92p), never over a direct link. [heard] says, member by member, whether
 * that member is heard in the call. Pure (`GroupPathTest`).
 */
internal fun groupPath(
    paths: List<TalkPath>,
    casts: Boolean = false,
    heard: List<Boolean> = emptyList(),
): TalkPath =
    paths
        .mapIndexed { i, path -> groupMemberPath(path, casts, heard.getOrElse(i) { false }) }
        .minByOrNull { it.ordinal } ?: TalkPath.NONE

/**
 * One member's way for a group frame, from [path], its way as a 1:1 chunk would go: a radio way as it is, a fading
 * Bluetooth link as Bluetooth (a group chunk takes no report-driven relay copy beside it), and anything the radios do
 * not reach — a direct link, a relay — through the relay as a cast where this phone [casts] the group's frames
 * ([TalkPath.SPOOL] once the member is [heard] in the call, [TalkPath.CAST_UNSEEN] before), else no way at all.
 */
internal fun groupMemberPath(
    path: TalkPath,
    casts: Boolean,
    heard: Boolean,
): TalkPath =
    when (path) {
        TalkPath.WIFI_AWARE, TalkPath.BLUETOOTH_CODED, TalkPath.BLUETOOTH, TalkPath.FLOODED -> {
            path
        }

        TalkPath.FADING -> {
            TalkPath.BLUETOOTH
        }

        TalkPath.DIRECT_LINK, TalkPath.LOSSY, TalkPath.SPOOL, TalkPath.CAST_UNSEEN, TalkPath.NONE -> {
            when {
                !casts -> TalkPath.NONE
                heard -> TalkPath.SPOOL
                else -> TalkPath.CAST_UNSEEN
            }
        }
    }

/**
 * Whom a group session's link and path are read for (C-3.15-15): of [members], those listed in the call ([connected],
 * [GroupCallState.connected]), or all of them while none is, since a first listener comes by one of their ways. A member
 * who never joined says nothing of how the call's voices go: in the field run of 2026-12-05 one who stayed out of the
 * call came into a phone's Bluetooth range and its bursts read as Bluetooth, while everyone in the call was reached only
 * through the relay.
 */
internal fun pathMembers(
    members: List<String>,
    connected: Set<String>,
): List<String> = members.filter { it in connected }.ifEmpty { members }

/**
 * A group session's link as it changes: the best one the frame of any member in the call would take ([pathMembers],
 * [groupLink]), with [connected] who is listed in it now, and through the relay where the group's frames are cast (ADR
 * 2026-12.f92p). Whether they are is looked at again on a clock, since a relay's hello, a re-mint and a rekey arrive on no
 * flow this can watch, and each new answer goes to [casting] too.
 */
internal fun groupLinks(
    mesh: TalkLinks,
    group: GroupCallState,
    connected: Flow<Set<String>>,
    casting: (Boolean) -> Unit,
): Flow<TalkLink> {
    val casts =
        flow {
            while (true) {
                emit(mesh.groupCasts(group.groupId))
                delay(GROUP_CAST_LOOK_MS)
            }
        }.distinctUntilChanged()
            .onEach(casting)
    val byMember = combine(group.members.map { m -> mesh.linkTo(m) { false }.map { m to it } }) { it.toMap() }
    return combine(byMember, connected.distinctUntilChanged(), casts) { links, present, on ->
        pathMembers(group.members, present)
            .mapNotNull { links[it] }
            .map { groupLink(it, on) }
            .minByOrNull { it.ordinal } ?: TalkLink.NONE
    }.distinctUntilChanged()
}

/**
 * The group session's relay notice as it changes (docs/VOICE_CALLS.md C-3.15-21, [TalkLinks.groupRelayGap]): null outside
 * a group session, else looked at again every [GROUP_CAST_LOOK_MS], since a relay's hello, a ticket, a member's flag and
 * a member coming into range arrive on no flow this can watch. Cold, so it looks only while the call screen collects it.
 */
@OptIn(ExperimentalCoroutinesApi::class) // flatMapLatest is an experimental kotlinx API
internal fun groupRelayGaps(
    links: TalkLinks?,
    sessions: Flow<GroupCallState?>?,
): Flow<GroupRelayGap?> {
    if (links == null || sessions == null) return flowOf(null)
    return sessions
        .map { it?.groupId }
        .distinctUntilChanged()
        .flatMapLatest { groupId ->
            if (groupId == null) {
                flowOf(null)
            } else {
                flow<GroupRelayGap?> {
                    while (true) {
                        emit(links.groupRelayGap(groupId))
                        delay(GROUP_CAST_LOOK_MS)
                    }
                }
            }
        }.distinctUntilChanged()
}

/**
 * One member's [TalkLink] as a group frame goes: a radio link or a radio path as it is, and a direct link or a relay as
 * the relay where this phone [casts] the group's frames (ADR 2026-12.f92p), else none.
 */
internal fun groupLink(
    link: TalkLink,
    casts: Boolean,
): TalkLink =
    when (link) {
        TalkLink.DIRECT, TalkLink.MESH -> link
        TalkLink.DIRECT_LINK, TalkLink.SPOOL, TalkLink.NONE -> if (casts) TalkLink.SPOOL else TalkLink.NONE
    }

/**
 * A group session's talk key, beaconed from the join until the session ends ([beacon], `MeshManager.sendGroupTalkKey`):
 * each key [kids] names (the join's, and each a roster change mints) at once, again [GROUP_BEACON_AGAIN_MS] later, then
 * every [GROUP_BEACON_MS].
 */
private suspend fun beaconing(
    groupId: String,
    sid: String,
    kids: Flow<Int?>,
    beacon: suspend (groupId: String, sid: String) -> Boolean,
    log: (String) -> Unit,
) {
    kids.distinctUntilChanged().collectLatest { kid ->
        if (kid == null) return@collectLatest
        if (!beacon(groupId, sid)) log("walkie: no beacon for $sid went out")
        delay(GROUP_BEACON_AGAIN_MS)
        while (true) {
            if (!beacon(groupId, sid)) log("walkie: no beacon for $sid went out")
            delay(GROUP_BEACON_MS)
        }
    }
}
