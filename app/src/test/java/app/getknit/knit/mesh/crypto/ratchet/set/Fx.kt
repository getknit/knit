package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.FrameOpened
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.InitArrived
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent.Started
import java.nio.ByteBuffer

/**
 * Shared builders for the core's tests: root-derived ids ordered by [sid]'s n (§2, revision 5), each with its root tag
 * and an alias from a made-up ephemeral; hours; and a fold over events.
 */
internal object Fx {
    const val MIN = 60_000L
    const val H = 60 * MIN

    /** Root tags far from the small ones the migration tests use directly. */
    private const val TAG_BASE = 1_000_000L
    private const val TAGS = 512

    /** `(id, tag)` for [TAGS] tags, sorted by id, so [sid]'s order is n's. */
    private val ordered: List<Pair<SessionId, Long>> =
        (0 until TAGS).map { TAG_BASE + it }.map { SessionId.ofRootTag(it) to it }.sortedBy { it.first }
    private val tags: Map<SessionId, Long> = ordered.toMap()

    /** A root-derived id whose unsigned order among [sid]'s is [n]'s. */
    fun sid(n: Int): SessionId = ordered[n].first

    /** The root tag of a [sid]. */
    fun tag(id: SessionId): Long = tags.getValue(id)

    /** A [sid]'s alias: the id of a made-up 32-byte ephemeral carrying its tag. */
    fun alias(id: SessionId): SessionId = SessionId.ofEphemeral(ByteBuffer.allocate(SessionId.EPHEMERAL_SIZE).putLong(tag(id)).array())

    /** The peer's prekeys are (1, 1) and this phone is ready toward it. */
    val CTX = SendContext(peerSpk = 1, peerKem = 1, readyPq = true)
    val PREKEYS = Prekeys(spk = 1, kem = 1)

    /**
     * The peer's init of the session [id] (a [sid]); [rootTag] overrides the root it derives (then [id] is only the
     * alias's source).
     */
    @Suppress("LongParameterList") // a test builder with every field defaulted
    fun init(
        id: SessionId,
        at: Long,
        now: Long,
        flagged: Boolean = false,
        kind: Kind = Kind.POST_QUANTUM,
        locked: Boolean = false,
        signed: Boolean = true,
        rootTag: Long = tag(id),
    ) = InitArrived(alias(id), kind, flagged, at, signed, locked, rootTag, now)

    /** Our own init of the session [id] (a [sid]). */
    fun start(
        id: SessionId,
        at: Long,
        flagged: Boolean = false,
        kind: Kind = Kind.POST_QUANTUM,
        prekeys: Prekeys = PREKEYS,
    ) = Started(alias(id), kind, flagged, prekeys, at, tag(id))

    fun opened(
        id: SessionId,
        now: Long,
        fresh: Boolean = false,
        carriedInit: Boolean = false,
        sentAt: Long? = null,
    ) = FrameOpened(id, fresh, carriedInit, sentAt, now)

    /** The set after [events] and every effect they emitted, in order. */
    class Run(
        val set: PeerSessions,
        val effects: List<SessionEffect>,
        val last: List<SessionEffect>,
    )

    fun play(
        vararg events: SessionEvent,
        from: PeerSessions = PeerSessions.EMPTY,
        ctx: SendContext = CTX,
        policy: SessionSetPolicy = SessionSetPolicy(),
    ): Run {
        var set = from
        val all = mutableListOf<SessionEffect>()
        var last = emptyList<SessionEffect>()
        for (e in events) {
            val step = SessionSet.step(set, e, ctx, policy)
            set = step.set
            last = step.effects
            all += step.effects
        }
        return Run(set, all, last)
    }

    fun PeerSessions.stateOf(id: SessionId): SessionState? = session(id)?.state
}
