package app.getknit.knit.mesh.bluetooth.ptt

import app.getknit.knit.mesh.bluetooth.BleSlotReserve
import app.getknit.knit.mesh.power.ElapsedWait
import app.getknit.knit.mesh.runRound
import app.getknit.knit.ptt.PttButtonEvent
import app.getknit.knit.ptt.PttButtonLink
import app.getknit.knit.ptt.PttDeviceRef
import app.getknit.knit.ptt.PttLinkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The [PttButtonLink] for a BLE push-to-talk puck (GitHub #71): one armed puck at a time, followed through a [PttDialer]
 * by [PttLinkPolicy]'s rules. Pure but for the dialer, so the ordering and the dial rules are JVM-tested
 * (`PttLinkSessionTest`); the Android half is [PttButtonGatt], and [pttButtonLink] builds the pair.
 *
 * **Order.** The binder thread only decodes and `trySend`s into one unlimited channel per dial, its disconnect included;
 * one consumer turns that into [events] through [PttEventOrder]. Nothing that touches a recorder or the disk runs on the
 * binder thread, and a press is never reordered against its release or the link's end. A link this session ends itself
 * (the adapter going off or bouncing) is ended through the same channel.
 *
 * **Generations.** Every [arm] and [disarm] starts a new generation, and [events] drops whatever an earlier one queued,
 * so a press heard just before a disarm never reaches the controller after it. State and battery writes from an ended
 * generation are dropped the same way.
 *
 * **Sightings.** When the stack can't place the puck ([PttLinkPolicy.needsSighting], a run of background refusals at
 * once, an unbonded puck after a stack restart) the session holds no client, reads WAITING, and runs a sighting scan
 * ([PttDialer.sight]); a hit takes the same path as [advertising], and the dial that follows is direct.
 *
 * **Drops.** A connection the stack dropped with its GATT table full ([PttDialEnd.DroppedByStack]) is reported to [slots],
 * where the mesh makes room, and reads [PttLinkState.NO_SLOT] while it does. A freed slot cuts the wait for the next
 * registration short and reads [PttLinkState.SLOT_FREED] (that press was lost: hold it again) until a link, the adapter
 * going off or bouncing, or the end of the arming; so does a drop once the mesh gave its link up, as nothing more is freed
 * ([PttLinkPolicy.stateFor]). The slot goes back on a disarm, a re-arm and every terminal end.
 *
 * **Clocks.** [clock] is `elapsedRealtime`, which every event carries; the session's own waits (a failure's backoff, the
 * second low-power ask, the settle before a low-power ask against sparse parameters, the background registration's
 * re-assert, the scan's pacing) run on [ElapsedWait] over it. A direct connect's wait is `BoardGatt`'s, which stretches,
 * bounded by the stack's own 30 s connect timeout.
 */
internal class PttLinkSession(
    private val dialer: PttDialer,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val sdkInt: Int,
    private val slots: BleSlotReserve = BleSlotReserve(clock),
    private val log: (String) -> Unit,
) : PttButtonLink {
    private class Stamped(
        val generation: Long,
        val event: PttButtonEvent,
    )

    private val out = Channel<Stamped>(Channel.UNLIMITED)
    private val lock = Any()

    @Volatile
    private var generation = 0L
    private var job: Job? = null
    private var sightings: Channel<Unit>? = null
    private val elapsedWait = ElapsedWait(clock)

    private val _state = MutableStateFlow(PttLinkState.IDLE)
    override val state: StateFlow<PttLinkState> = _state.asStateFlow()

    private val _battery = MutableStateFlow<Int?>(null)
    override val battery: StateFlow<Int?> = _battery.asStateFlow()

    override val events: Flow<PttButtonEvent> =
        out.receiveAsFlow().filter { it.generation == generation }.map { it.event }

    override fun arm(device: PttDeviceRef) {
        // Upper case on the way in: the stack refuses a lower-case address, which a policy check would let through.
        val ref = PttLinkPolicy.normalized(device)
        synchronized(lock) {
            stopLocked()
            val g = ++generation
            val seen = Channel<Unit>(Channel.CONFLATED)
            sightings = seen
            _battery.value = null
            _state.value = PttLinkState.DIALING
            dialer.watch(ref.address)
            job = scope.launch { follow(ref, g, seen) }
        }
    }

    override fun disarm() {
        synchronized(lock) {
            stopLocked()
            generation++
            _battery.value = null
            _state.value = PttLinkState.IDLE
        }
    }

    /**
     * The puck was seen advertising (a companion-device appear event): a hint that a direct dial would find it now. Acted
     * on while the link waits (at most one direct dial per [PttLinkPolicy.SIGHTING_DIAL_GAP_MS]); never the only way
     * back, since the background registration is.
     */
    override fun advertising() {
        synchronized(lock) { sightings }?.trySend(Unit)
    }

    private fun stopLocked() {
        job?.cancel()
        job = null
        sightings = null
        dialer.closeAll() // synchronous: a disarm, or the service's onDestroy, leaves no client behind
        letGo()
    }

    /** The puck is no longer followed: its edges go unheard, and the mesh has its link budget back. */
    private fun letGo() {
        dialer.watch(null)
        slots.release()
    }

    private fun setState(
        g: Long,
        s: PttLinkState,
    ) {
        synchronized(lock) {
            if (g != generation) return
            _state.value = s
            if (s in TERMINAL) letGo()
        }
    }

    private fun setBattery(
        g: Long,
        percent: Int,
    ) {
        synchronized(lock) { if (g == generation) _battery.value = percent }
    }

    private fun reportDrop(g: Long) {
        synchronized(lock) { if (g == generation) slots.onDrop() }
    }

    private fun emit(
        g: Long,
        event: PttButtonEvent,
    ) {
        out.trySend(Stamped(g, event))
    }

    /** One armed generation: dial, follow, back off, until disarmed or terminal. */
    private suspend fun follow(
        device: PttDeviceRef,
        g: Long,
        seen: Channel<Unit>,
    ) {
        val who = PttLinkPolicy.tail(device.address)
        // The bond is read from a stack that is up: with the adapter off it reads none, and would arm a bonded puck unbonded.
        if (!dialer.adapterOn.value) {
            setState(g, PttLinkState.WAITING)
            dialer.adapterOn.first { it }
        }
        val bonded = dialer.bonded(device.address)
        if (!PttLinkPolicy.addressUsable(device.address, device.addressType, bonded)) {
            log("ptt $who address not followable (type=${device.addressType} bonded=$bonded)")
            setState(g, PttLinkState.FAILED)
            return
        }
        val waitsForSighting = PttLinkPolicy.needsSighting(sdkInt, device.addressType, bonded)
        val loop = Loop(device, g, seen, who, bonded, waitsForSighting)
        loop.run()
    }

    private inner class Loop(
        private val device: PttDeviceRef,
        private val g: Long,
        private val seen: Channel<Unit>,
        private val who: String,
        private val requireBond: Boolean,
        private val waitsForSighting: Boolean,
    ) {
        private var failures = 0
        private var serviceAbsent = 0
        private var fastRefusals = 0
        private var lastDirectAt: Long? = null
        private var lastScanAt: Long? = null

        // The stack's cache has lost the address (a run of background refusals at once, or a restart of an unbonded
        // puck's stack): no background registration until a sighting has put it back.
        private var cacheCold = false

        // Failed sighting dials back off the next one: the elapsed-clock time before which no sighting earns a dial (and
        // no sighting scan starts), and whether the dial about to run was earned by a sighting.
        private var sightingNotBefore = 0L
        private var sightingEarned = false

        // The stack dropped the last connection and nothing has been freed since: NO_SLOT, whatever the next dial does.
        // Once a slot was freed after one, SLOT_FREED until a link or a stack restart ([PttLinkPolicy.stateFor]).
        private val dropRun = PttDropRun()
        private var noSlot = false
        private var slotFreed = false
        private var freedSeen = slots.freed.value
        private var freedDial = false

        // When a slot was freed under the dial running, or the last one: a drop it ends in soon after was already under way.
        private var freedInDialAt: Long? = null

        private fun waiting() = show(direct = false)

        private fun show(direct: Boolean) = setState(g, PttLinkPolicy.stateFor(noSlot, slotFreed, slots.room(), direct))

        private fun dropsOver() {
            dropRun.reset()
            noSlot = false
            slotFreed = false
        }

        /** The mesh gave a slot up: the next registration is worth making at once. */
        private fun onFreed() {
            freedSeen = slots.freed.value
            val said = noSlot || slotFreed
            dropsOver()
            slotFreed = said
            if (said) waiting()
            log("ptt $who a slot was freed")
        }

        private fun earnsDial(): Boolean = PttLinkPolicy.sightingDial(clock(), lastDirectAt, sightingNotBefore)

        // Arm dials direct; a puck whose address type can't be named waits for a sighting even then.
        private var mode: PttDialMode? = if (waitsForSighting) null else PttDialMode.DIRECT

        private val background: PttDialMode? get() = if (waitsForSighting || cacheCold) null else PttDialMode.BACKGROUND

        /** The adapter came (back) on: the stack restarted, and with it its cache of an unbonded puck's address. */
        private fun restarted() {
            failures = 0
            fastRefusals = 0
            dropsOver() // the stack's table went with it
            if (!dialer.bonded(device.address)) cacheCold = true
            mode = background
        }

        suspend fun run() {
            while (true) {
                val dialMode = nextDialMode() ?: continue
                var terminal = false
                runRound({ e ->
                    log("ptt $who dial threw ${e.javaClass.simpleName}")
                    failures++
                    mode = background
                    pause(PttLinkPolicy.backoffMs(failures))
                }) { terminal = attempt(dialMode) }
                if (terminal) return
            }
        }

        // The next dial's mode; null after a wait that settled nothing (Bluetooth came back, or bounced meanwhile).
        private suspend fun nextDialMode(): PttDialMode? {
            if (!dialer.adapterOn.value) {
                dropsOver()
                waiting()
                log("ptt $who waiting for bluetooth")
                dialer.adapterOn.first { it }
                restarted() // nothing a failure measured still holds
                return null
            }
            return mode ?: awaitSighting()
        }

        /**
         * Waits with no client, a sighting scan running, for a sighting that earns a direct dial; null when the adapter
         * went off or bounced meanwhile.
         */
        private suspend fun awaitSighting(): PttDialMode? {
            waiting()
            log("ptt $who waiting for a sighting")
            val edge = dialer.adapterOnEdges.value
            return coroutineScope {
                val scan = launch { scanForSighting() }
                val adapter = adapterChange(edge)
                try {
                    var dial: PttDialMode? = null
                    while (dial == null) {
                        val sighted =
                            select {
                                seen.onReceive { true }
                                adapter.onAwait { false }
                            }
                        if (!sighted) {
                            if (dialer.adapterOn.value) restarted()
                            break
                        }
                        if (earnsDial()) {
                            dial = PttDialMode.DIRECT
                            sightingEarned = true
                        }
                    }
                    // A sighting puts the address back in the stack's table: background registrations may follow.
                    if (dial != null) cacheCold = false
                    dial
                } finally {
                    scan.cancel()
                    adapter.cancel()
                }
            }
        }

        /**
         * Sighting scans, paced; a hit takes [advertising]'s path into [seen]. Runs until cancelled. Held off, and stopped,
         * while another component's connect holds the radio ([PttDialer.connectBusy]): scanning starves connects (shape 10).
         */
        private suspend fun scanForSighting() {
            while (true) {
                val wait = PttLinkPolicy.scanWaitMs(clock(), lastScanAt, sightingNotBefore)
                if (wait > 0) elapsedWait.sleep(wait)
                if (dialer.connectBusy.value) {
                    log("ptt $who sighting scan held: a connect holds the radio")
                    dialer.connectBusy.first { !it }
                }
                lastScanAt = clock()
                val sight =
                    coroutineScope {
                        val busy = async { dialer.connectBusy.first { it } }
                        val scan = async { dialer.sight(device, PttLinkPolicy.SCAN_WINDOW_MS) }
                        val got: PttSight? =
                            select {
                                scan.onAwait { it }
                                busy.onAwait { null }
                            }
                        busy.cancel()
                        scan.cancel()
                        got
                    }
                log("ptt $who sighting scan ${sight?.name?.lowercase() ?: "stopped: a connect holds the radio"}")
                if (sight == PttSight.HIT) seen.trySend(Unit)
            }
        }

        /** One dial and, if it opens, the link's life. True when the session must stop (terminal). */
        private suspend fun attempt(dialMode: PttDialMode): Boolean {
            val edge = dialer.adapterOnEdges.value
            val started = clock()
            val viaSighting = dialMode == PttDialMode.DIRECT && sightingEarned
            sightingEarned = false
            if (dialMode == PttDialMode.DIRECT) lastDirectAt = started
            show(direct = dialMode == PttDialMode.DIRECT)
            val window = if (dialMode == PttDialMode.DIRECT) PttLinkPolicy.DIRECT_WINDOW_MS else PttLinkPolicy.BACKGROUND_WINDOW_MS
            val request = PttDialRequest(dialMode, window, requireBond, PttLinkPolicy.leAddressType(sdkInt, device.addressType))
            log("ptt $who dial ${dialMode.name.lowercase()} window=${window}ms")
            val outcome = dialOnce(request, edge)
            return when (outcome) {
                Outcome.LinkEnded -> {
                    failures = 0
                    serviceAbsent = 0
                    fastRefusals = 0
                    cacheCold = false
                    sightingNotBefore = 0L
                    mode = background
                    false
                }

                Outcome.Bounced -> {
                    if (dialer.adapterOn.value) restarted() else mode = background
                    false
                }

                Outcome.Expired -> {
                    settle(PttDialEnd.TimedOut, dialMode, clock() - started, viaSighting = false)
                }

                Outcome.Sighted -> {
                    mode = PttDialMode.DIRECT
                    sightingEarned = true
                    false
                }

                is Outcome.Ended -> {
                    settle(outcome.end, dialMode, clock() - started, viaSighting)
                }
            }
        }

        private suspend fun settle(
            end: PttDialEnd,
            dialMode: PttDialMode,
            elapsedMs: Long,
            viaSighting: Boolean,
        ): Boolean {
            log("ptt $who dial ${dialMode.name.lowercase()} ended $end after ${elapsedMs}ms")
            val dropped = end == PttDialEnd.DroppedByStack
            val drops = if (dropped) noteDrop() else 0
            return when (val step = PttLinkPolicy.after(end, dialMode, elapsedMs, failures, serviceAbsent, fastRefusals, drops)) {
                is PttLinkPolicy.Step.Terminal -> {
                    log("ptt $who ${step.state.name.lowercase()}")
                    setState(g, step.state)
                    true
                }

                is PttLinkPolicy.Step.AwaitSighting -> {
                    log("ptt $who background refused at once ${PttLinkPolicy.FAST_REFUSAL_RUN}x: waiting for a sighting")
                    failures = step.failures
                    serviceAbsent = step.serviceAbsent
                    fastRefusals = 0
                    cacheCold = true
                    mode = null
                    false
                }

                is PttLinkPolicy.Step.Retry -> {
                    failures = step.failures
                    serviceAbsent = step.serviceAbsent
                    fastRefusals = step.fastRefusals
                    if (viaSighting && !dropped) backOffSightings(end, elapsedMs, step.waitMs)
                    // A dropped puck was just heard, so one that only a sighting may dial is dialed direct again.
                    mode =
                        when {
                            step.mode == PttDialMode.DIRECT -> PttDialMode.DIRECT
                            dropped -> background ?: PttDialMode.DIRECT
                            else -> background
                        }
                    if (step.waitMs > 0) {
                        waiting()
                        pause(step.waitMs)
                    }
                    false
                }
            }
        }

        /**
         * Counts a drop, tells the mesh, and returns how many its run holds. 0, with nothing counted or said, for one that
         * was under way when a slot was freed ([PttLinkPolicy.FREED_EXCUSE_MS]): no second signal would clear NO_SLOT, and
         * the slot is worth a registration at once. A later one met a table filled again, and asks.
         */
        private fun noteDrop(): Int {
            if (freedInDialAt?.let { clock() - it <= PttLinkPolicy.FREED_EXCUSE_MS } == true) {
                log("ptt $who dropped around the freed slot: again at once")
                freedDial = true
                return 0
            }
            val drops = dropRun.onDrop(clock())
            noSlot = true
            reportDrop(g)
            log("ptt $who drop $drops in a row: again in ${PttLinkPolicy.dropWaitMs(drops)}ms")
            return drops
        }

        /** A dial a sighting earned did not open: the next sighting waits before it earns another. */
        private fun backOffSightings(
            end: PttDialEnd,
            elapsedMs: Long,
            waitMs: Long,
        ) {
            if (PttLinkPolicy.sightingDialFailed(end, elapsedMs)) {
                failures++
                sightingNotBefore = clock() + PttLinkPolicy.backoffMs(failures)
                log("ptt $who sighting dial failed: next not before ${PttLinkPolicy.backoffMs(failures)}ms")
            } else if (waitMs > 0) {
                sightingNotBefore = clock() + waitMs // already a failure: the next sighting waits it out too
            }
        }

        /**
         * A failure's backoff on the elapsed clock (a relink waits on it, ADR 2026-10.pj9w), cut short by an adapter
         * bounce (the stack restarted: dial again at once), a freed slot or a sighting that earns a direct dial.
         */
        private suspend fun pause(ms: Long) {
            val edge = dialer.adapterOnEdges.value
            coroutineScope {
                val bounce = async { dialer.adapterOnEdges.first { it != edge } }
                val freed = async { awaitFreed() }
                val wait = async { elapsedWait.receiveWithin(seen, ms) }
                val cut =
                    select {
                        bounce.onAwait { Cut.BOUNCE }
                        freed.onAwait { Cut.FREED }
                        wait.onAwait { if (it != null) Cut.SIGHTING else Cut.NONE }
                    }
                bounce.cancel()
                freed.cancel()
                wait.cancel()
                when (cut) {
                    Cut.BOUNCE -> {
                        restarted()
                    }

                    Cut.FREED -> {
                        onFreed()
                        freedDial = true
                    }

                    Cut.SIGHTING -> {
                        if (earnsDial()) {
                            mode = PttDialMode.DIRECT
                            sightingEarned = true
                        }
                    }

                    Cut.NONE -> {}
                }
            }
        }

        private suspend fun awaitFreed() {
            slots.freed.first { it != freedSeen }
        }

        /** Runs one dial against the adapter and sightings, and follows the link it opens until it ends. */
        private suspend fun dialOnce(
            request: PttDialRequest,
            edge: Long,
        ): Outcome =
            coroutineScope {
                val inbox = Channel<PttLinkItem>(Channel.UNLIMITED)
                val order = PttEventOrder()
                val forward =
                    launch {
                        for (item in inbox) {
                            order.take(item).forEach { event ->
                                if (event is PttButtonEvent.Other) log("ptt $who other ${event.code}")
                                emit(g, event)
                            }
                            if (order.ended) break
                        }
                    }
                val connected = AtomicBoolean(false)
                // Undispatched: the client is registered by the time this returns, so the wake lock can go.
                val dial =
                    async(start = CoroutineStart.UNDISPATCHED) { dialer.dial(device, request, inbox) { connected.set(true) } }
                if (freedDial) dialer.dropRunOver()
                freedDial = false
                val adapter = adapterChange(edge)
                try {
                    var outcome = awaitDial(request, dial, adapter, connected)
                    // A stack going down drops its ACLs too: a bounce inside the drop's grace is a bounce.
                    val bounced = !dialer.adapterOn.value || dialer.adapterOnEdges.value != edge
                    if (outcome == Outcome.Ended(PttDialEnd.DroppedByStack) && bounced) outcome = Outcome.Bounced
                    when {
                        outcome is Outcome.Ended && outcome.end is PttDialEnd.Opened -> {
                            keepLink(outcome.end, inbox, forward, adapter)
                        }

                        else -> {
                            // Not opened: the core closed its client. A dial cut short leaves its client to closeAll.
                            if (outcome !is Outcome.Ended) {
                                dial.cancelAndJoin()
                                dialer.closeAll()
                            }
                            inbox.trySend(PttLinkItem.Disconnected(PttLinkPolicy.STATUS_NOT_OPENED, clock()))
                            forward.join()
                            outcome
                        }
                    }
                } finally {
                    adapter.cancel()
                    inbox.close()
                }
            }

        private suspend fun awaitDial(
            request: PttDialRequest,
            dial: Deferred<PttDialEnd>,
            adapter: Deferred<Unit>,
            connected: AtomicBoolean,
        ): Outcome =
            coroutineScope {
                // The background registration's re-assert, on the elapsed clock: BoardGatt's own window stretches while
                // the CPU sleeps, which would leave an accept-list entry the stack dropped in silence standing for as
                // long as the phone dozes.
                val expiry =
                    async {
                        if (request.mode == PttDialMode.BACKGROUND) elapsedWait.sleep(request.windowMs) else awaitCancellation()
                    }
                // A registration still standing needs no new one when a slot is freed: only the state and the run move.
                val freed = async { awaitFreed() }
                // Nor when the mesh stops making room on the clock (an ask that lapsed): only what it says moves.
                val room = launch { followRoom(request.mode == PttDialMode.DIRECT, connected) }
                freedInDialAt = null
                var expired = false
                var result: Outcome? = null
                while (result == null) {
                    val next =
                        select<Outcome?> {
                            dial.onAwait { Outcome.Ended(it) }
                            adapter.onAwait { Outcome.Bounced }
                            seen.onReceive { Outcome.Sighted }
                            if (freedInDialAt == null) freed.onAwait { null }
                            if (!expired) expiry.onAwait { Outcome.Expired }
                        }
                    // A sighting is acted on only while a background registration waits for the connect: during a
                    // direct dial, or once the puck has connected and the setup runs, it is the same puck already being
                    // reached. The re-assert likewise never cuts a setup in progress (and fires once).
                    val waiting = request.mode == PttDialMode.BACKGROUND && !connected.get()
                    if (next == Outcome.Expired) expired = true
                    if (next == null) {
                        freedInDialAt = clock()
                        onFreed()
                    }
                    val acts =
                        when (next) {
                            Outcome.Sighted -> waiting && earnsDial()
                            Outcome.Expired -> waiting
                            null -> false
                            else -> true
                        }
                    if (acts) result = next
                }
                expiry.cancel()
                freed.cancel()
                room.cancel()
                checkNotNull(result)
            }

        /** The open link's life: until it drops, or the adapter goes off or bounces. */
        private suspend fun keepLink(
            opened: PttDialEnd.Opened,
            inbox: Channel<PttLinkItem>,
            forward: Job,
            adapter: Deferred<Unit>,
        ): Outcome =
            coroutineScope {
                dropsOver()
                dialer.dropRunOver()
                setState(g, PttLinkState.CONNECTED)
                opened.battery?.let { setBattery(g, it) }
                log("ptt $who link up profile=${opened.profile} battery=${opened.battery}")
                val reask =
                    launch {
                        elapsedWait.sleep(PttLinkPolicy.PRIORITY_REASK_MS)
                        log("ptt $who low-power re-ask requested=${opened.link.lowPower()}")
                    }
                val params = launch { holdParams(opened.link) }
                try {
                    val bounced =
                        select {
                            forward.onJoin { false }
                            adapter.onAwait { true }
                        }
                    if (bounced) inbox.trySend(PttLinkItem.Disconnected(PttLinkPolicy.STATUS_ADAPTER, clock()))
                    forward.join()
                    log("ptt $who link lost${if (bounced) " (adapter)" else ""}")
                    if (bounced) Outcome.Bounced else Outcome.LinkEnded
                } finally {
                    reask.cancel()
                    params.cancel()
                    opened.link.close()
                }
            }

        /**
         * Asks for LOW_POWER again when the link settles on parameters too sparse to survive idle
         * ([PttLinkPolicy.paramsTooSparse]). The puck's own land about 5–10 s after the link is up, which races the timed
         * re-ask above, and the host applies whichever came last: on the P9 the puck's won three links of five, and two of
         * those dropped (`0x08`) about 3 min later with nobody touching the puck (the third's log ended first). Each ask
         * waits for sparse parameters to have stood [PttLinkPolicy.PARAMS_SETTLE_MS]: a newer update restarts the wait and
         * a fit one ends it. An ask refused, or taken with no update after it, is followed by another after the same wait.
         * One link makes at most [PttLinkPolicy.PARAMS_MAX_ASKS], whatever became of them, then lives with what it has. A
         * stack that never reports an update leaves this silent, and the timed re-ask the only one.
         */
        private suspend fun holdParams(link: PttOpenLink) {
            var asks = 0
            var gaveUp = false
            link.linkParams.collectLatest { p ->
                if (!PttLinkPolicy.paramsTooSparse(p)) return@collectLatest
                while (asks < PttLinkPolicy.PARAMS_MAX_ASKS) {
                    elapsedWait.sleep(PttLinkPolicy.PARAMS_SETTLE_MS)
                    asks++
                    log("ptt $who conn params sparse: low-power ask $asks/${PttLinkPolicy.PARAMS_MAX_ASKS} requested=${link.lowPower()}")
                }
                elapsedWait.sleep(PttLinkPolicy.PARAMS_SETTLE_MS)
                if (!gaveUp) log("ptt $who conn params still sparse after $asks asks: kept")
                gaveUp = true
            }
        }

        /**
         * Says again what the link is whenever what the mesh does about the button's entry may have moved on the clock alone
         * (an ask lapsed, a shed overdue: [BleSlotReserve.msUntilRoomDue]), on the elapsed clock, while the dial waits for a
         * connect; never while no drop is said. A freed slot has its own signal. Runs until cancelled.
         */
        private suspend fun followRoom(
            direct: Boolean,
            connected: AtomicBoolean,
        ) {
            while (true) {
                elapsedWait.sleep((if (noSlot) slots.msUntilRoomDue() else null) ?: awaitCancellation())
                if (!connected.get()) show(direct)
            }
        }

        /** Completes when the adapter goes off, or a `STATE_ON` edge passes [edge]: every handle is stale either way. */
        private fun CoroutineScope.adapterChange(edge: Long): Deferred<Unit> =
            async {
                coroutineScope {
                    val off = async { dialer.adapterOn.first { !it } }
                    val bounce = async { dialer.adapterOnEdges.first { it != edge } }
                    select {
                        off.onAwait { }
                        bounce.onAwait { }
                    }
                    off.cancel()
                    bounce.cancel()
                }
            }
    }

    private sealed interface Outcome {
        data class Ended(
            val end: PttDialEnd,
        ) : Outcome

        /** An opened link ran its course and dropped. */
        data object LinkEnded : Outcome

        /** The adapter went off or bounced under the dial or the link. */
        data object Bounced : Outcome

        /** A sighting cut a background wait short for a direct dial. */
        data object Sighted : Outcome

        /** A background registration's window ran out on the elapsed clock: made afresh, as a timeout. */
        data object Expired : Outcome
    }

    private enum class Cut { NONE, BOUNCE, FREED, SIGHTING }

    private companion object {
        val TERMINAL = setOf(PttLinkState.NEEDS_PAIRING, PttLinkState.FAILED)
    }
}
