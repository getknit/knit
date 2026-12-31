package app.getknit.knit.mesh

import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RelayEnvelope

/**
 * A chat frame carried for store-and-forward: the decoded routing [envelope] plus the immutable,
 * re-floodable core — the frame [signed] bytes and their [sig]. The throwaway routing counters
 * (ttl/hops) are deliberately NOT stored: a fresh [app.getknit.knit.mesh.protocol.WireEnvelope] wrapper
 * is stamped around [signed]/[sig] each time the frame is re-served, so it re-floods with a full hop
 * budget. A plain class (it holds [ByteArray]s); identity is the frame id ([envelope].id).
 */
class CarriedFrame(
    val envelope: RelayEnvelope,
    val sig: ByteArray,
    val signed: ByteArray,
)

/**
 * Durable store of chat frames carried for store-and-forward, abstracted so [ForwardSync] stays free of
 * Android/Room (and unit-testable). The app's implementation is backed by the encrypted database (see
 * `ForwardRepository`); methods are `suspend` because they read/write it. DM, group, and broadcast-room
 * chat frames are stored (all signed, so a carrier authenticates without decrypting); a DM carries a
 * cleartext recipient to deliver toward, a group its roster, and a broadcast neither (offered to all).
 */
@Suppress("TooManyFunctions") // custody's one seam: each read a caller needs bounded is its own query, a fake's default beside it
interface ForwardStore {
    /**
     * The longest `signed` a `profile` frame may have (#234). Custody refuses a longer one, and the inbound door
     * (`InboundPipeline.verifyInbound`) reads this same value, so a store configured lower lowers both.
     */
    val maxProfileSignedBytes: Int get() = ForwardRepository.DEFAULT_MAX_PROFILE_SIGNED_BYTES

    /**
     * Persists [frame] seen at [now], tagged [origin] ([ORIGIN_SELF]/[ORIGIN_RELAY]). The implementation
     * stamps a frame-global TTL (`sentAt + ttl`) and enforces the storage caps; a frame whose id is already
     * held is ignored. Returns whether the frame is now (or already was) in custody. False means we do not hold it,
     * so the caller must skip follow-on custody work like pulling the frame's attachment blob: it was **refused**
     * (its `signed` is over the byte cap, checked first, ADR 2026-10.mqzv; dead on arrival — its frame-global expiry
     * has passed, e.g. a skewed-clock peer re-served a frame every node has swept; dated past the future window; or a
     * group frame whose roster is not its own, ADR 2026-10.7mqm), or the caps **evicted it in the write that stored
     * it**. Below the row cap every node holding the same frames answers alike; at the cap the choice reads who holds
     * what (the custody-carry-policy contract's §5).
     *
     * [source] is the proven neighbour [frame] arrived from, or null when unknown, unproven or our own. It counts as one
     * of the frame's holders in its own write, and is recorded only if the row is held afterwards (the contract's §3 and
     * §5). One method on purpose: a decorator built with `by` delegation that overrode a shorter overload would let this
     * one through past its own override, and go inert without a word.
     */
    suspend fun store(
        frame: CarriedFrame,
        origin: Int,
        now: Long,
        source: String? = null,
    ): Boolean

    /** Non-expired carried frames (at [now]), newest first, for re-offering to a freshly-joined neighbor. */
    suspend fun liveFrames(now: Long): List<CarriedFrame>

    /**
     * Every non-expired carried frame (at [now]) as an answer reads it, its bytes left out ([IndexedFrame]): what a paced
     * round orders and charges, so it loads only what it sends ([liveFramesByIds]). The default derives it from
     * [liveFrames], numbering `receivedAt` down that read's order so a fake's newest-first order is the index's; the Room
     * implementation reads a projection.
     */
    suspend fun liveIndex(now: Long): List<IndexedFrame> {
        val live = liveFrames(now)
        return live.mapIndexed { i, carried ->
            val env = carried.envelope
            IndexedFrame(
                id = env.id,
                type = env.type,
                senderId = env.senderId,
                recipientId = env.recipientId,
                groupId = env.group?.id,
                sentAt = env.sentAt,
                receivedAt = (live.size - i).toLong(),
                cost = IndexedFrame.wireCost(carried.sig.size, carried.signed.size),
            )
        }
    }

    /** Ids of the non-expired carried frames (at [now]) — advertised to a neighbor for the data-path id-diff. */
    suspend fun liveIds(now: Long): List<String>

    /**
     * The non-expired carried frames among [ids] (at [now]), newest first by `sentAt` — the long-range re-offer,
     * chosen by id from our unacked DMs (ADR 2026-10.a4pm; its relayed half went with ADR 2026-10.rp3s), and the frames a
     * paced custody round sends. The default derives it from [liveFrames]; the Room implementation reads the rows by key,
     * in chunks under SQLite's bind limit.
     */
    suspend fun liveFramesByIds(
        ids: Collection<String>,
        now: Long,
    ): List<CarriedFrame> {
        val wanted = ids.toHashSet()
        return liveFrames(now).filter { it.envelope.id in wanted }.sortedWith(NEWEST_FIRST)
    }

    /**
     * The non-expired carried **group chat** frames (at [now]) authored by anyone but [excludingSender] — what the
     * custody replay re-enters once a late seed lands (`MeshManager.replayCustodiedGroupFrames`). The default derives
     * it from [liveFrames]; the Room implementation queries the indexed `groupId` column, so a phone in no group
     * answers with zero rows and decodes nothing.
     */
    suspend fun liveGroupChatFrames(
        excludingSender: String,
        now: Long,
    ): List<CarriedFrame> =
        liveFrames(now).filter {
            it.envelope.group != null && it.envelope.type == FrameType.CHAT && it.envelope.senderId != excludingSender
        }

    /**
     * The non-expired carried **DM chat** frames (at [now]) [senderId] addressed to [recipientId], oldest first by `sentAt`
     * then id: what a replay after an adoption re-enters (`MeshManager.replayAnchoredInit`, the relay-reroot contract's
     * rule 4). Bounded by the pair's own rows: the Room implementation selects on the indexed `recipientId` column with the
     * sender beside it, and loads the bytes of those rows alone, never all of custody. The default derives it from
     * [liveFrames].
     */
    suspend fun liveDmChatFrames(
        senderId: String,
        recipientId: String,
        now: Long,
    ): List<CarriedFrame> =
        liveFrames(now)
            .filter {
                val env = it.envelope
                env.type == FrameType.CHAT && env.group == null && env.senderId == senderId && env.recipientId == recipientId
            }.sortedWith(OLDEST_FIRST)

    /**
     * Content hashes referenced by a carried chat frame whose blob we don't yet hold — the carrier's side of
     * the "still-missing blobs" set. Re-requested on startup / neighbor-join so a carrier keeps pulling the
     * image it is custodying until it (or the frame's TTL) resolves. Each maps to the author of the earliest frame
     * naming it, whom the re-armed want asks first (ADR 2026-10.f7gg). Live frames only at [now]: one past its TTL is
     * carried by nobody, so nothing re-arms a pull for it (#195).
     */
    suspend fun attachmentsNeedingFetch(now: Long): Map<String, String>

    /**
     * Every carried frame naming an attachment whose blob we don't yet hold, one entry per frame: whom it is for and
     * when we took it into custody. What [CarrierPullPolicy] reads to hold a pull back while the recipient is linked
     * (ADR 2026-10.g24x). The default reads no frames, so with a Bluetooth limit set every carried hash is held
     * fast-only (`MeshManager.unopenedForUs`): a fake that carries attachments overrides it; the Room implementation
     * reads the rows.
     */
    suspend fun carriedAttachments(now: Long): List<CarriedAttachment> = emptyList()

    /**
     * [carriedAttachments] for the one attachment [hash]: whether a neighbour's ask for a blob no message row names is a
     * message request's held back (#282, `RequestHold.carriedHeld`). The default filters [carriedAttachments].
     */
    suspend fun carriedAttachmentsNaming(
        hash: String,
        now: Long,
    ): List<CarriedAttachment> = carriedAttachments(now).filter { it.hash == hash }

    /** The carried frame [id]'s cleartext recipient, or null if not held. */
    suspend fun recipientOf(id: String): String?

    /**
     * Whether custody holds [id] by [now]: a live row only. A row past its frame-global expiry that the sweep has not
     * reached is absent here, as it is to every live read, and a later copy under its id is stored over it (the
     * session-set contract's §6, revision 95, knit-next #400): counting it held refused a re-send with a fresh `sentAt`
     * until the next sweep, and the router's `SeenSet` then dropped the neighbours' re-serves of it.
     */
    suspend fun has(
        id: String,
        now: Long,
    ): Boolean

    /**
     * The carried frame [id] as this store holds it — the bytes every plane must put on air for that id
     * (ADR 2026-09.y5f3): a second signing of the same id over content that moved underneath it is a variant
     * no digest can reconcile. Null when not held or expired. The default walks [liveFrames]; the Room
     * implementation reads the row.
     */
    suspend fun frame(
        id: String,
        now: Long,
    ): CarriedFrame? = liveFrames(now).firstOrNull { it.envelope.id == id }

    /**
     * When this store first took the live frame [id], on this phone's clock, or null when it holds none by [now]. A re-serve
     * of a held id is ignored by [store], so this is the first arrival for as long as the row lives. Read by one local
     * presentation rule (`DeclineGate`, #386) and by no custody, relay or carry decision: it is a
     * per-node value, and a decision keyed on it would split the digests. The default holds nothing.
     */
    suspend fun receivedAt(
        id: String,
        now: Long,
    ): Long? = null

    suspend fun remove(id: String)

    /**
     * Drops every frame whose TTL has elapsed by [now], and every frame longer than custody's byte cap (#227); returns
     * how many were removed.
     */
    suspend fun sweepExpired(now: Long): Int

    companion object {
        /**
         * [store] origin: a frame relayed for others. Diagnostic only (the Your mesh count reads it): no quota, eviction
         * or fold reads origin, or our own outbox would hold rows no carrier can match (ADR 006).
         */
        const val ORIGIN_RELAY = 0

        /** [store] origin: a frame this device authored. Diagnostic only, as [ORIGIN_RELAY]. */
        const val ORIGIN_SELF = 1

        /** `sentAt ASC, id ASC` — [liveDmChatFrames]' order, as its Room query reads it. */
        private val OLDEST_FIRST: Comparator<CarriedFrame> =
            compareBy<CarriedFrame> { it.envelope.sentAt }.thenBy { it.envelope.id }

        /** `sentAt DESC, id DESC` — the Room queries' order, so a default and the database agree on a tie. */
        private val NEWEST_FIRST: Comparator<CarriedFrame> =
            compareByDescending<CarriedFrame> { it.envelope.sentAt }.thenByDescending { it.envelope.id }
    }
}

/** One carried frame naming attachment [hash]: its cleartext recipient (null for a group or room frame), when we took
 *  it into custody, its author, its group if it is a group's, and whether we are in that group (the store does not
 *  know: its reader fills it in) ([ForwardStore.carriedAttachments]). [roster] is the member list the frame itself
 *  carries (`RelayEnvelope.group`), null for a frame with none: it says a group frame is ours before any group row
 *  does — a member whose seed is late holds the frame and no row (ADR 2026-10.js2p). [declaredSize] is the size a
 *  room post declares in the clear (ADR 2026-10.hmfe), null for any other frame or a post that declares none: the
 *  database re-arm judges a room post we hold no row for by it, as the row would be. */
data class CarriedAttachment(
    val hash: String,
    val recipientId: String?,
    val carriedAt: Long,
    val senderId: String? = null,
    val groupId: String? = null,
    val member: Boolean = false,
    val roster: Set<String>? = null,
    val declaredSize: Long? = null,
    // The frame's own `sentAt`: a DM's carrier pulls it through until a custody window past it (#195, ADR 2026-10.2drc).
    val sentAt: Long? = null,
    // Whether a message row named the hash when custody read it, so a room post's [declaredSize] was not loaded
    // ([ForwardDao.carriedAttachments]): the re-arm holds such a post whose row went before its rows' read (#141).
    val rowCovered: Boolean = false,
    // A group frame's departed list, as its own bytes carry it: with [roster], whom the frame is addressed to, which is
    // what says a stranger's group frame is ours alone or somebody else's too (#282, `RequestHold.conversationOf`).
    val departed: Set<String>? = null,
)
