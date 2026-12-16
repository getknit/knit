package app.getknit.knit.mesh.bluetooth

/**
 * One opened L2CAP server and what became of it. Its flags change only inside [PsmRotation], under its monitor; the
 * server's accept loop ([AcceptLoop]) reads [parked] without it.
 */
internal class HeldListener<S : Any>(
    val server: S,
) {
    /**
     * The plane is down and this listener was kept (ADR 2026-12.7fay): a client is closed unread. Set by
     * [PsmRotation.release], cleared by [PsmRotation.rotate] alone.
     */
    @Volatile var parked = false

    /** Its accept loop is over: the only evidence that the stack's listener is gone. */
    @Volatile var ended = false

    /** The addresses whose ACL this pause already armed ([PsmRotation.armsParked]). */
    val armed = HashSet<String>()
}

/**
 * The L2CAP responder's listeners: which one the advert names, and what a rotation, a teardown and a listener's death do
 * to it. Two ways, by the phone's stack ([ListenerPolicy]).
 *
 * **Android 11 and later: a fresh PSM at every blinding rotation** (ADR 2026-11.xp6d's 5b amendment; the maintainer's
 * decision of 2026-11-03). Bytes 21–22 of the presence advert name the responder's PSM, and it otherwise survives every
 * rotation: a scanner that sees tag A at PSM p go off the air and tag B at PSM p come on, milliseconds apart, links the
 * two (the security design pass). The LE dynamic PSM range is 0x80–0xFF, shared by every app on the phone, and AOSP hands
 * PSMs out round-robin from the last one allocated, so a plain re-open is usually p + 1: linkable too. So a rotation first
 * allocates and closes a random number of throwaway servers (0–15, the caller's `SecureRandom` draw), then opens
 * the one it advertises. The residual: 128 values, so it helps in a crowd and little alone.
 *
 * The old server keeps accepting for [graceMs] (one dial timeout, Coded's 25 s watchdog plus margin), so a dial that
 * read the old advert just before it stopped still lands; a socket it accepted outlives its server socket (to verify on
 * the lab phones). The wiring closes the servers [due] hands back once their grace is over.
 *
 * The order is the contract (`PsmRotationTest`): throwaways open and close first, then the new server opens, and only
 * then is the old one handed to its grace; a new server that fails to open leaves the old one current (the advert keeps
 * its PSM rather than naming none).
 *
 * **Android 10: one listener, never churned** (ADR 2026-12.7fay, GitHub #70). A closed listener can leak a slot of
 * the stack there, so a rotation opens no throwaways and keeps the live listener (a new tag at the same PSM: the
 * maintainer's accepted cost), and a teardown parks it instead of closing it. Only its accept loop's end says it is gone:
 * the Bluetooth process can outlive an adapter "off" (Location's Bluetooth scanning holds it up), and can restart with no
 * teardown of ours between. A listener that died is replaced within [budget]. [rotate] is the only way out of the park,
 * and the wiring calls it only inside `AdvertWriter.install`'s prepare or the fenced raise, so nothing stale takes a
 * stopped plane's listener back.
 *
 * Pure: the opener and the accept loop's launch ([start], called once per advertised server, in [rotate] alone) are
 * passed in. Every method holds this object's monitor, and [close] for a teardown's or a throwaway's server is the only
 * close on a live one.
 */
internal class PsmRotation<S : Any>(
    private val open: () -> S?,
    private val close: (S) -> Unit,
    private val graceMs: Long = GRACE_MS,
    // No defaults for these two: a wiring that dropped one would churn Android 10's listeners, or accept nobody.
    private val policy: ListenerPolicy,
    private val budget: ReopenBudget = ReopenBudget(),
    private val start: (HeldListener<S>) -> Unit,
) {
    /** How a [rotate] came by its listener. */
    enum class Outcome {
        OPENED,

        /** A no-churn stack's live listener, taken as it is. */
        KEPT,

        /** The stack would not open one (an 11+ stack keeps the old one, if it has one). */
        REFUSED,

        /** A no-churn stack has none, and [ReopenBudget] lets none be opened yet. */
        WITHHELD,
    }

    /** What a [rotate] leaves to advertise: [server] is null when there is nothing to name. */
    data class Turn<S : Any>(
        val server: S?,
        val outcome: Outcome,
    )

    private var held: HeldListener<S>? = null
    private val retiring = ArrayList<Pair<S, Long>>()

    /** The server the advert names now, or null before the first [rotate], after a closing [release] or a death. */
    val current: S? @Synchronized get() = held?.server

    /**
     * Whether there is a listener for the advert to name: on a no-churn stack a live one that is not parked. On 11+ a
     * listener that ended under a standing advert still counts (the next rotation replaces it, as it always has). Read
     * without the monitor, which a rotation holds through its blocking opens: [ListenerHealth] reads it on the main thread.
     */
    @Volatile var listening = false
        private set

    // Holds the monitor: after every change of [held] or its park.
    private fun noteListening() {
        listening = held?.parked == false
    }

    /**
     * The listener to advertise from [now] on: on 11+ a fresh one behind [throwaways] throwaway allocations (the caller's
     * draw, 0 for a clear bring-up), the old one handed to its grace (closed by [due] from [now] + [graceMs]); on a
     * no-churn stack the live one, taken back if it was parked, else a fresh one if [budget] allows, [throwaways] ignored.
     */
    @Synchronized
    fun rotate(
        now: Long,
        throwaways: Int,
    ): Turn<S> {
        if (policy.keepsListener) return keepOrOpen(now)
        repeat(throwaways.coerceIn(0, MAX_THROWAWAYS)) { open()?.let(close) }
        val fresh = open() ?: return Turn(held?.server, Outcome.REFUSED)
        held?.let { retiring += it.server to now + graceMs }
        return adopt(fresh)
    }

    private fun keepOrOpen(now: Long): Turn<S> {
        held?.let {
            it.parked = false
            noteListening()
            return Turn(it.server, Outcome.KEPT)
        }
        val opensAt = budget.opensAt()
        if (opensAt == null || now < opensAt) return Turn(null, Outcome.WITHHELD)
        val fresh = open() ?: return Turn(null, Outcome.REFUSED)
        budget.onOpened(now)
        return adopt(fresh)
    }

    // Held before its loop starts, so a loop that ends at once still finds its own listener to end.
    private fun adopt(fresh: S): Turn<S> {
        val listener = HeldListener(fresh)
        held = listener
        noteListening()
        start(listener)
        return Turn(fresh, Outcome.OPENED)
    }

    /**
     * The plane went down (a stop, the adapter off, or on again before a bring-up): a no-churn stack's listener is parked,
     * every other one closed, the current and those in their grace.
     */
    fun release() {
        val closing =
            synchronized(this) {
                val listener = held
                if (policy.keepsListener) {
                    if (listener != null && !listener.parked) {
                        listener.armed.clear() // a new pause; a second teardown inside one is not
                        listener.parked = true
                        noteListening()
                    }
                    return
                }
                val all = retiring.map { it.first } + listOfNotNull(listener?.server)
                retiring.clear()
                held = null
                noteListening()
                all
            }
        closing.forEach(close)
    }

    /**
     * [listener]'s accept loop ended at [now]. True when it was a no-churn stack's listener, now forgotten: the caller closes the
     * dead socket object, and unless it was parked the advert names a PSM nobody answers. One that died parked costs no
     * budget: a pause is when the stack restarts unseen, and only the person's resume opens the next.
     */
    @Synchronized
    fun onEnded(
        listener: HeldListener<S>,
        now: Long,
    ): Boolean {
        listener.ended = true
        if (!policy.keepsListener || held !== listener) return false
        held = null
        noteListening()
        if (listener.parked) budget.reset() else budget.onDied(now)
        return true
    }

    /** Whether [address], whose channel to the parked [listener] was just closed, gets its ACL armed: once a pause, bounded. */
    @Synchronized
    fun armsParked(
        listener: HeldListener<S>,
        address: String,
    ): Boolean = listener.armed.size < MAX_PARKED_ARMS && listener.armed.add(address)

    /**
     * When the next [rotate] may have a listener to name (in the past: now), or null when a no-churn stack's re-opens are
     * spent. A parked one is only taken back, which costs nothing.
     */
    @Synchronized
    fun opensAt(): Long? = if (policy.keepsListener && held == null) budget.opensAt() else Long.MIN_VALUE

    /** The adapter came on: a fresh stack owes nothing for the listeners the last one leaked. */
    @Synchronized
    fun onAdapterOn() = budget.reset()

    /** The retired servers whose grace is over at [now], removed: the caller closes each. */
    @Synchronized
    fun due(now: Long): List<S> {
        val out = retiring.filter { it.second <= now }.map { it.first }
        retiring.removeAll { it.second <= now }
        return out
    }

    /** When the next retired server's grace ends, or null when none is waiting. */
    @Synchronized
    fun nextDueAt(): Long? = retiring.minOfOrNull { it.second }

    companion object {
        /** The most throwaway servers before the advertised one: a draw in 0..[MAX_THROWAWAYS]. */
        const val MAX_THROWAWAYS = 15

        /** How long a retired server keeps accepting: Coded's dial watchdog, the longer one, plus margin. */
        const val GRACE_MS = CodedPhyPolicy.CODED_CONNECT_TIMEOUT_MS + 5_000L

        /**
         * Addresses armed per pause after a parked close: each arm is a GATT client registration, of 32 per device, and a
         * dialer can rotate its address. A phone holds at most eight LE connections.
         */
        const val MAX_PARKED_ARMS = 8
    }
}
