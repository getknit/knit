package app.getknit.knit.mesh.bluetooth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The seam the push-to-talk button asks [BluetoothMeshTransport] for room through (ADR 2026-12.9f2t, the 2026-12-15
 * amendment), beside [BleConnectArbiter]. Android's GATT table holds 8 LE connections for the whole phone, and with it
 * full the stack drops the button's connection with no callback. An app can neither see nor reserve an entry, so the
 * mesh gives one of its own up and stays a link smaller until the button is disarmed.
 *
 * The button's side: [onDrop] for each connection the stack dropped, [freed] to register again on, [release] on a
 * disarm, a re-arm and every terminal end. The mesh's side reads:
 * - **The hush.** A drop keeps new mesh dials and GATT payload reads off for [HUSH_MS], and while it asks ([hushed]).
 * - **The ask.** Every drop asks for a slot at once ([pendingAsk]), the first one too: a refused puck most likely
 *   goes back to sleep until it is pressed long again (seen on the one BS-PTT we have), so the
 *   next drop is the user's next press. The answer may first wait for an entry the mesh holds only for a moment
 *   ([awaitDown]): a dial or a read of its own that was running, or an orphan ACL it lets go. If that ACL goes down, its
 *   entry is the slot and no link goes; if not, the same ask goes on to a link, at most one per arming ([onShed]). An ask
 *   no link could answer lapses after [ASK_MS].
 * - **The budget.** [cap], captured once when the link goes and kept here, so it outlives a transport restart.
 *
 * Until a drop, every read answers as if this class were not there. Android-free and thread-safe.
 */
class BleSlotReserve(
    private val clock: () -> Long,
) {
    /** What the mesh holds to now: [cap] links; [hushUntil] and [askedAt] on [clock]. */
    data class Hold(
        val hushUntil: Long? = null,
        val askedAt: Long? = null,
        val orphansTried: Boolean = false,
        val cap: Int? = null,
    )

    /**
     * What the mesh does about the button's entry, for what the button says ([room]): nothing ([NONE]: no ask stands, it
     * lapsed, or an entry of the mesh's own was freed); making room ([MAKING]: an ask stands, or the link given up has not
     * freed its entry yet); or done for this arming ([KEPT]: the link went and its entry is free, nothing more will go).
     */
    enum class Room { NONE, MAKING, KEPT }

    private class Awaited(
        val addresses: Set<String>,
        val token: Long,
    )

    private val lock = Any()
    private val _hold = MutableStateFlow(Hold())
    private val _freed = MutableStateFlow(0L)
    private var awaited: Awaited? = null

    // The addresses whose ACL went down since the ask began, and has not come up again: a read's can beat its result.
    private val down = HashSet<String>()
    private var shedAddress: String? = null
    private var shedAt = 0L
    private var tokens = 0L

    /** Moves on every change the mesh's loops must look at again. */
    val hold: StateFlow<Hold> = _hold.asStateFlow()

    /** Counts the entries given up: it moves once the ACL is down, or when that edge is overdue. */
    val freed: StateFlow<Long> = _freed.asStateFlow()

    /** The stack dropped the button's connection. Nothing once a link went. */
    fun onDrop() {
        synchronized(lock) {
            val held = _hold.value
            if (held.cap != null) return
            val now = clock()
            val asks = !pending(held, now)
            if (asks) {
                awaited = null
                down.clear()
            }
            _hold.value =
                held.copy(
                    hushUntil = now + HUSH_MS,
                    askedAt = if (asks) now else held.askedAt,
                    orphansTried = held.orphansTried && !asks,
                )
        }
    }

    /** The button no longer wants a slot: the mesh has its whole budget back. */
    fun release() {
        synchronized(lock) {
            awaited = null
            down.clear()
            shedAddress = null
            _hold.value = Hold()
        }
    }

    /** The link budget in force: the lower of the [debug] cap and the reserved one, null when neither is set. */
    fun cap(debug: Int?): Int? = listOfNotNull(debug, _hold.value.cap).minOrNull()

    /** Whether new dials and GATT payload reads wait for the button. */
    fun hushed(): Boolean = pendingAsk() != null || _hold.value.hushUntil?.let { clock() < it } == true

    /**
     * Whether the mesh holds all its reserved budget allows: then it dials nobody, not even for a stronger link, so the
     * peer given up starts no swap chain and no spared peer is evicted. [used] (links and dials in flight) is read only under one.
     */
    fun full(
        debug: Int?,
        used: () -> Int,
    ): Boolean = _hold.value.cap != null && cap(debug)?.let { used() >= it } == true

    /** How long until the hush or the ask runs out, or null with neither running. */
    fun msUntilDue(): Long? {
        val held = _hold.value
        val now = clock()
        return listOfNotNull(held.hushUntil, held.askedAt?.plus(ASK_MS)).map { it - now }.filter { it > 0 }.minOrNull()
    }

    /**
     * What the mesh does about the button's entry now. The budget is taken at the shed, seconds before the closed link's
     * ACL frees the entry, so a shed reads [Room.MAKING] until [freed] moves, or [FREED_OVERDUE_MS] past it: a transport
     * stopped before its overdue check must not leave it so for good.
     */
    fun room(): Room =
        synchronized(lock) {
            val held = _hold.value
            val now = clock()
            when {
                held.cap != null -> if (awaited != null && now - shedAt < FREED_OVERDUE_MS) Room.MAKING else Room.KEPT
                pending(held, now) -> Room.MAKING
                else -> Room.NONE
            }
        }

    /** How long until [room] stops reading [Room.MAKING] on the clock alone, or null while it reads anything else. */
    fun msUntilRoomDue(): Long? =
        synchronized(lock) {
            if (room() != Room.MAKING) return null
            val held = _hold.value
            val due = if (held.cap != null) shedAt + FREED_OVERDUE_MS else checkNotNull(held.askedAt) + ASK_MS
            (due - clock()).coerceAtLeast(1L)
        }

    /** The ask waiting for an answer, or null. */
    fun pendingAsk(): Hold? = _hold.value.takeIf { pending(it, clock()) }

    /** Ends an ask nobody could answer in [ASK_MS]; true once per ask. */
    fun lapsed(): Boolean =
        synchronized(lock) {
            val held = _hold.value
            if (held.askedAt == null || pending(held, clock())) return false
            _hold.value = held.copy(askedAt = null)
            true
        }

    /** The orphan ACLs were looked at for this ask: once is enough, the connect loop runs on every sighting. */
    fun onOrphansTried() {
        synchronized(lock) { _hold.value = _hold.value.copy(orphansTried = true) }
    }

    /** Whether the answer waits for an ACL to go down ([awaitDown]). */
    fun awaiting(): Boolean = synchronized(lock) { awaited != null }

    /**
     * Connections of the mesh's own at [addresses], each holding a table entry, are ending while the ask stands: the first
     * ACL of them to go down is the slot. The token [onOverdue] takes; null with no ask, or when one is down already.
     */
    fun awaitDown(addresses: Set<String>): Long? =
        synchronized(lock) {
            if (pendingAsk() == null) return null
            if (addresses.any { it in down }) {
                free()
                return null
            }
            await(awaited?.addresses.orEmpty() + addresses)
        }

    /**
     * The link at [address], one of [links], is about to be closed for the button. The budget is taken here, before the close,
     * so nothing fills the gap. The token [onOverdue] takes, or null when the ask is gone (a disarm came first): close
     * nothing then.
     */
    fun onShed(
        address: String?,
        links: Int,
    ): Long? =
        synchronized(lock) {
            val held = _hold.value
            if (held.askedAt == null || held.cap != null) return null
            val cap = (links - 1).coerceIn(1, PromotionConfig.DEFAULT_MAX_LINKS)
            _hold.value = held.copy(askedAt = null, cap = cap)
            shedAddress = address
            shedAt = clock()
            await(setOfNotNull(address))
        }

    /** An ACL went down; true when it was one awaited, whose table entry is free now. */
    fun onAclDown(address: String): Boolean =
        synchronized(lock) {
            if (_hold.value.askedAt != null) down += address
            val hit = awaited?.addresses?.contains(address) == true
            if (hit) free()
            hit
        }

    /** An ACL came up; true when it is the shed peer's: logged only, as no second link goes. */
    fun onAclUp(address: String): Boolean =
        synchronized(lock) {
            down -= address
            address == shedAddress
        }

    /**
     * [FREED_OVERDUE_MS] passed since [token] was handed out. A closed link's entry then counts as free though its edge never
     * came (true); anything else awaited is given up, and the ask, if it stands, goes on to a link.
     */
    fun onOverdue(token: Long): Boolean =
        synchronized(lock) {
            if (awaited?.token != token) return false
            awaited = null
            val shed = _hold.value.cap != null
            if (shed) free()
            shed
        }

    private fun await(addresses: Set<String>): Long {
        val token = ++tokens
        awaited = Awaited(addresses, token)
        return token
    }

    private fun free() {
        awaited = null
        down.clear()
        _hold.value = _hold.value.copy(askedAt = null)
        _freed.value += 1
    }

    private fun pending(
        held: Hold,
        now: Long,
    ): Boolean = held.askedAt?.let { now - it < ASK_MS } == true

    companion object {
        /** How long one drop keeps new mesh dials and GATT payload reads off. */
        const val HUSH_MS = 30_000L

        /**
         * How long an ask stands. Long enough for the slowest dial of ours to end (a Coded one, 25 s and two 5 s stages), its
         * ACL to be found still up (8 s) and the youngest link to reach the 20 s it must be held.
         */
        const val ASK_MS = 75_000L

        /** A closed link's ACL goes 1.2-4.2 s later (ADR 2026-10.b8yf); past this its edge is taken as lost. */
        const val FREED_OVERDUE_MS = 8_000L
    }
}
