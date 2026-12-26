package app.getknit.knit.mesh.bluetooth.ptt

import app.getknit.knit.mesh.bluetooth.AclDropWatch
import app.getknit.knit.mesh.bluetooth.BleSlotReserve
import app.getknit.knit.mesh.bluetooth.LinkParams
import app.getknit.knit.mesh.bluetooth.meshcore.NusLinkPolicy
import app.getknit.knit.ptt.PttButtonEvent
import app.getknit.knit.ptt.PttDeviceRef
import app.getknit.knit.ptt.PttLinkState
import java.util.Locale
import java.util.UUID

/**
 * The PTT button link's decisions, Android-free and clock-free (the session passes `now`), modelled on
 * `BoardDialPolicy` (ADR 2026-09.hp88) and held to the bluetooth design pass on GitHub #71:
 *
 * - **Who dials, and how.** A puck sleeps and advertises only briefly after a press, so a direct dial to it usually
 *   meets nothing: on P9 one timed out after the stack's 30 s with status 147 while `autoConnect` linked at the next
 *   press (FINDINGS 2026-12-13). A **direct** dial, at most [DIRECT_WINDOW_MS], is made on arm and on a sighting (a
 *   companion-device appear event, [sightingDial]) only; every other dial is **background**: the controller holds the
 *   address on its accept list at low duty and connects when the puck next advertises. No dial per drop, no hourly
 *   direct net: a dropped link is a puck gone to sleep, and its next press is the reconnect.
 * - **Failures back off.** A refusal inside [INSTANT_REFUSAL_MS] (a 133 for an address the stack can't place, a 147 at
 *   once) is a failure, as are a connect that never started and a failed setup: the next dial waits [backoffMs], never a
 *   tight loop. Only a window that genuinely ran out (a direct dial's [DIRECT_WINDOW_MS], or the stack's own 30 s, or a
 *   background registration's [BACKGROUND_WINDOW_MS]) goes on at once, to a background registration.
 * - **Pairing is terminal.** An authentication or encryption status at the subscribe ([AUTH_STATUSES]), or a puck armed
 *   bonded that has lost the bond, is [PttLinkState.NEEDS_PAIRING]: a background retry would raise a pairing prompt
 *   with nobody looking, and a puck that forgets its keys at power-off would loop on it.
 * - **Re-registration.** Every adapter `STATE_ON` edge (an edge counter, not a level) re-registers the client; the
 *   session acts on it.
 * - **A sighting when the stack can't place the puck.** `autoConnect` needs the address in the stack's cache, and a dial
 *   with no type names it public. So a puck whose type is unknown, or random before API 33 ([needsSighting]), a puck
 *   whose background registrations are refused at once [FAST_REFUSAL_RUN] times in a row (an uncached address, hp88),
 *   and an unbonded puck after a stack restart (the cache went with it) wait for a **sighting** with no client: a
 *   hardware-filtered low-power scan for its address ([SCAN_WINDOW_MS] windows, starts at least [SCAN_START_GAP_MS]
 *   apart) or a companion-device appear event, and then dial direct. Never an endless background loop the stack refuses.
 * - **A drop is not a refusal** (ADR 2026-12.9f2t, the 2026-12-15 amendment). [PttDialEnd.DroppedByStack] says the phone's
 *   GATT table was full, nothing about the puck: the registration is made afresh after [dropWaitMs], and no other streak
 *   moves. The BS-PTT, the one button tried, wakes only to a long press, and asleep it neither advertises nor heeds a short
 *   one. A refusal most likely sends it back to sleep, so what connects on that registration is the next long press.
 */
@Suppress("TooManyFunctions") // every pure decision of the button's link, each small and tested apart
internal object PttLinkPolicy {
    /** A direct dial's window: short, since a sleeping puck answers none and the arbiter pauses the mesh scan for it. */
    const val DIRECT_WINDOW_MS = 10_000L

    /**
     * How long one background registration waits before it is made afresh: a re-assert of a one-shot request (shape 5),
     * for a stack that lets an accept-list entry go with no callback. Registering again costs no airtime.
     */
    const val BACKGROUND_WINDOW_MS = 30 * 60_000L

    /** A refusal this soon after the dial began is the stack refusing it, not a window that ran out. */
    const val INSTANT_REFUSAL_MS = 3_000L

    /** The first failure's wait, doubled per failure in a row up to [FAILURE_CAP_MS]. */
    const val FAILURE_BASE_MS = 5_000L

    const val FAILURE_CAP_MS = 5 * 60_000L

    /** At most one sighting-driven direct dial this often: a sighting is a hint, and each direct dial holds the arbiter. */
    const val SIGHTING_DIAL_GAP_MS = 30_000L

    /** Background refusals inside [INSTANT_REFUSAL_MS] in a row that mean the stack can't place the address. */
    const val FAST_REFUSAL_RUN = 2

    /**
     * One sighting scan's window. Low power and filtered in the controller on the puck's address, so nothing but the puck
     * wakes the app; ended at the first hit, and well short of the stack's 30-minute opportunistic demotion.
     */
    const val SCAN_WINDOW_MS = 10 * 60_000L

    /**
     * The least time between two sighting scan starts. Android gives an app five starts per 30 s, shared with the mesh's
     * presence and side scans, which ration themselves by a gap between their own starts (`SideScanPolicy`,
     * `BluetoothMeshTransport.nextWindowAt`); this scan does the same and so takes at most one start a minute, and a start
     * refused as too frequent (6) waits out the gap like any other.
     */
    const val SCAN_START_GAP_MS = 60_000L

    /** The first drop's wait, doubled per drop in one run ([PttDropRun]) up to [DROP_CAP_MS]. */
    const val DROP_BASE_MS = 1_000L

    const val DROP_CAP_MS = 30_000L

    /** This long with no drop ends a run. */
    const val DROP_RUN_GAP_MS = 60_000L

    /** A drop within this of a freed slot met the table as it was before: the watch's grace, and a second for its verdict. */
    const val FREED_EXCUSE_MS = AclDropWatch.GRACE_MS + 1_000L

    /** A puck that twice in a row serves no known button service is not followed ([PttLinkState.FAILED]). */
    const val SERVICE_ABSENT_LIMIT = 2

    /**
     * When the low-power ask is made again after the setup's: a central's own first parameters can land after an ask
     * (dqvb's amendment: discovery's unlock re-sends them) and undo it with no callback we can see.
     */
    const val PRIORITY_REASK_MS = 4_000L

    /**
     * The fewest times a puck must listen within one supervision timeout for its idle link to be kept as it is
     * ([paramsTooSparse]). The spec's floor is 2 and Apple's accessory guidelines ask for 3. On the P9 (Android 17) with the
     * BS-PTT, idle links on the puck's own request (90–97 ms, latency 19, 6 s: 3.1–3.3 listens) dropped with `0x08` about
     * 3 min in, both of the two whose logs ran that long, and two on LOW_POWER (100–125 ms, latency 7, 5 s: 5.0–5.2) held
     * for 14 and 25 min (2026-12-15, 2026-12-22). Sized between the two, not on one latency value.
     */
    const val PARAMS_MIN_LISTENS = 4

    /**
     * How long sparse parameters must stand before the low-power ask is made again. The host keeps one set of wanted
     * parameters per link and holds a second update until the first completes, so the last ask wins: an ask of ours that
     * was queued behind the puck's request lands on its own 5–5.6 s after it (2026-12-15 14:11, 2026-12-22 02:36). Waiting
     * past that spares an ask, and a link that dropped did so minutes later.
     */
    const val PARAMS_SETTLE_MS = 8_000L

    /**
     * The most low-power asks one link makes against sparse parameters. A puck that requests its own again after every ask
     * is left with them after this many: the two never fight for the link's life.
     */
    const val PARAMS_MAX_ASKS = 3

    /** Insufficient authentication (5), insufficient encryption (15), `GATT_AUTH_FAIL` (137), as MeshCore reads them. */
    val AUTH_STATUSES: Set<Int> = NusLinkPolicy.AUTH_STATUSES

    // Our own statuses, beside the stack's (all positive) and the -1 of an op the stack refused.

    /** The link was ended because the adapter went off or bounced. */
    const val STATUS_ADAPTER = -10

    /** The dial ended without opening, or was cancelled for a better one. */
    const val STATUS_NOT_OPENED = -11

    /** A puck armed bonded is no longer bonded. */
    const val STATUS_BOND_LOST = -12

    /** An op's callback never came. */
    const val STATUS_TIMEOUT = -13

    /** The stack threw instead of answering an op. */
    const val STATUS_STACK_THREW = -14

    // `BluetoothDevice.ADDRESS_TYPE_PUBLIC` / `_RANDOM` (API 31), here so the policy stays Android-free.
    const val ADDRESS_TYPE_PUBLIC = 0
    const val ADDRESS_TYPE_RANDOM = 1

    private const val API_TIRAMISU = 33
    private const val OCTETS = 6
    private const val HEX = 16
    private const val RANDOM_KIND_SHIFT = 6
    private const val STATIC_RANDOM = 0b11
    private const val US_PER_MS = 1_000L

    /** What the session does after a dial that did not open. */
    sealed interface Step {
        /** Dial again in [mode] after [waitMs], carrying the streaks on. */
        data class Retry(
            val mode: PttDialMode,
            val waitMs: Long,
            val failures: Int,
            val serviceAbsent: Int,
            val fastRefusals: Int = 0,
        ) : Step

        /** The stack can't place the puck: no client, wait for a sighting, then dial direct. */
        data class AwaitSighting(
            val failures: Int,
            val serviceAbsent: Int,
        ) : Step

        /** Stop: [state] until the user re-arms. */
        data class Terminal(
            val state: PttLinkState,
        ) : Step
    }

    /**
     * The step after [end] of a dial in [mode] that ran [elapsedMs], with [failures], [serviceAbsent] and background
     * refusals at once ([fastRefusals]) in a row, and [drops] in the current run, this one included.
     */
    @Suppress("LongParameterList") // the streaks, each moved by a different end
    fun after(
        end: PttDialEnd,
        mode: PttDialMode,
        elapsedMs: Long,
        failures: Int,
        serviceAbsent: Int,
        fastRefusals: Int = 0,
        drops: Int = 0,
    ): Step {
        fun now() = Step.Retry(PttDialMode.BACKGROUND, 0L, failures, serviceAbsent)

        fun failed(absent: Int = serviceAbsent) = Step.Retry(PttDialMode.BACKGROUND, backoffMs(failures + 1), failures + 1, absent)
        return when (end) {
            is PttDialEnd.Opened -> {
                Step.Retry(PttDialMode.BACKGROUND, 0L, 0, 0)
            }

            PttDialEnd.TimedOut -> {
                now()
            }

            is PttDialEnd.Refused -> {
                afterRefusal(mode, elapsedMs < INSTANT_REFUSAL_MS, failures, serviceAbsent, fastRefusals)
            }

            PttDialEnd.DroppedByStack -> {
                Step.Retry(PttDialMode.BACKGROUND, dropWaitMs(drops), failures, serviceAbsent, fastRefusals)
            }

            // The dial reads the stack and the flag trails it by a broadcast: backing off keeps that from spinning.
            PttDialEnd.AdapterOff, PttDialEnd.NotStarted, is PttDialEnd.SetupFailed -> {
                failed()
            }

            PttDialEnd.ServiceAbsent -> {
                if (serviceAbsent + 1 >= SERVICE_ABSENT_LIMIT) Step.Terminal(PttLinkState.FAILED) else failed(serviceAbsent + 1)
            }

            is PttDialEnd.NeedsPairing -> {
                Step.Terminal(PttLinkState.NEEDS_PAIRING)
            }

            PttDialEnd.NoHardware, PttDialEnd.Unsupported -> {
                Step.Terminal(PttLinkState.FAILED)
            }
        }
    }

    /**
     * A direct dial the stack ended after its own window (147 at 30 s) ran out like a timeout; a refusal at once, or any
     * background refusal, is the stack saying no. A run of background refusals at once is an address the stack can't
     * place: a sighting, not more of the same.
     */
    private fun afterRefusal(
        mode: PttDialMode,
        instant: Boolean,
        failures: Int,
        serviceAbsent: Int,
        fastRefusals: Int,
    ): Step {
        val failed = Step.Retry(PttDialMode.BACKGROUND, backoffMs(failures + 1), failures + 1, serviceAbsent)
        return when {
            mode == PttDialMode.DIRECT && !instant -> Step.Retry(PttDialMode.BACKGROUND, 0L, failures, serviceAbsent)
            mode == PttDialMode.DIRECT || !instant -> failed
            fastRefusals + 1 >= FAST_REFUSAL_RUN -> Step.AwaitSighting(failures + 1, serviceAbsent)
            else -> failed.copy(fastRefusals = fastRefusals + 1)
        }
    }

    /** The wait before the dial after [failures] failures in a row. */
    fun backoffMs(failures: Int): Long = doubled(failures, FAILURE_BASE_MS, FAILURE_CAP_MS)

    /**
     * What the button's link says while no link stands (ADR 2026-12.9f2t, the 2026-12-25 amendment). [noSlot]: the stack
     * dropped the last connection and nothing was freed since; [slotFreed]: a slot was freed after such a drop, so that
     * press was lost and the next long press links; [room]: what the mesh does about it now.
     * - A drop while the mesh makes room says so ([PttLinkState.NO_SLOT]). The budget is taken at the shed, seconds before
     *   the entry is free, and [BleSlotReserve.room] reads that gap as making room too.
     * - A drop once the link given up has freed its entry ([BleSlotReserve.Room.KEPT]) gets nothing more, and no freed slot
     *   is coming: [PttLinkState.SLOT_FREED], hold the button again. The entry is still kept, held a moment by another app or
     *   by the shed peer's refused re-dial (trial 2026-12-25). Read as NO_SLOT it would stand for good.
     * - A drop whose ask lapsed with nothing freed is a plain wait: nobody is making room, and the next press asks again.
     * - [PttLinkState.SLOT_FREED] holds over the registrations and the direct dials that follow, which never say DIALING over it.
     * - Otherwise a [direct] dial is DIALING, and a registration WAITING.
     */
    fun stateFor(
        noSlot: Boolean,
        slotFreed: Boolean,
        room: BleSlotReserve.Room,
        direct: Boolean,
    ): PttLinkState =
        when {
            noSlot && room == BleSlotReserve.Room.KEPT -> PttLinkState.SLOT_FREED
            noSlot && room == BleSlotReserve.Room.MAKING -> PttLinkState.NO_SLOT
            !noSlot && slotFreed -> PttLinkState.SLOT_FREED
            direct -> PttLinkState.DIALING
            else -> PttLinkState.WAITING
        }

    /** The wait before the registration after the [drops]th drop of a run. */
    fun dropWaitMs(drops: Int): Long = doubled(drops, DROP_BASE_MS, DROP_CAP_MS)

    private fun doubled(
        times: Int,
        base: Long,
        cap: Long,
    ): Long {
        if (times <= 0) return 0L
        var wait = base
        repeat(times - 1) { wait = (wait * 2).coerceAtMost(cap) }
        return wait
    }

    /**
     * Whether a sighting at [now] earns a direct dial, the last one having been at [lastDirectAt], and none before
     * [notBefore] (the backoff of failed sighting dials).
     */
    fun sightingDial(
        now: Long,
        lastDirectAt: Long?,
        notBefore: Long = 0L,
    ): Boolean = now >= notBefore && (lastDirectAt == null || now - lastDirectAt >= SIGHTING_DIAL_GAP_MS)

    /**
     * Whether a direct dial a sighting earned, ending as [end] after [elapsedMs], counts as a failure on top of what
     * [after] counts. A window that ran out (or the stack's own, a late refusal) is not a failure for a dial made on
     * spec, but one made because the puck was seen is: a puck that advertises and won't take a connection (edge of
     * range, held by another central, non-connectable adverts) is seen by every scan, and without a backoff it earns a
     * 10 s direct dial, with the mesh scan paused for it, once a scan gap for ever (cbbb1e0c's shape).
     */
    fun sightingDialFailed(
        end: PttDialEnd,
        elapsedMs: Long,
    ): Boolean = end == PttDialEnd.TimedOut || (end is PttDialEnd.Refused && elapsedMs >= INSTANT_REFUSAL_MS)

    /**
     * Whether an idle link on [params] gives the puck too few chances to be heard before the supervision timeout: fewer
     * than [PARAMS_MIN_LISTENS] listens (one every interval × (latency + 1)) in one timeout. Judged on that margin, not on
     * a latency or an interval alone, so it holds for a puck or an Android version that reads other numbers. A press is
     * not slowed by latency (a peripheral with data may send at any event), so only the link's survival is at stake.
     */
    fun paramsTooSparse(params: LinkParams): Boolean {
        val listenUs = params.intervalUs.toLong() * (params.latency.toLong() + 1)
        if (listenUs <= 0 || params.timeoutMs <= 0) return false
        return params.timeoutMs.toLong() * US_PER_MS < listenUs * PARAMS_MIN_LISTENS
    }

    /** The subscribe's failure [status] means the puck wants pairing. */
    fun needsPairing(status: Int): Boolean = status in AUTH_STATUSES

    /**
     * The type to dial [addressType] with on API [sdkInt]: `getRemoteLeDevice(address, type)` on 33+ when the association
     * saw a public or random address, else null, and the stack looks the type up itself.
     */
    fun leAddressType(
        sdkInt: Int,
        addressType: Int?,
    ): Int? =
        addressType?.takeIf {
            sdkInt >= API_TIRAMISU && (it == ADDRESS_TYPE_PUBLIC || it == ADDRESS_TYPE_RANDOM)
        }

    /**
     * Whether every dial on API [sdkInt] needs a fresh sighting first. A dial that can't name the address type (none
     * known on any API, or random before 33, which has no `getRemoteLeDevice`) is taken as public by a stack that never
     * scanned the address, so such a puck is dialled only straight after a sighting (a scan or a companion-device appear
     * event put it in the stack's table), and never left on the accept list under a guessed type. A [bonded] puck is
     * exempt: its bond record carries the type.
     */
    fun needsSighting(
        sdkInt: Int,
        addressType: Int?,
        bonded: Boolean,
    ): Boolean = !bonded && (addressType == null || (sdkInt < API_TIRAMISU && addressType == ADDRESS_TYPE_RANDOM))

    /**
     * How long to wait before the next sighting scan may start at [now], the last having started at [lastStartAt]: the
     * start gap, and no scan before [notBefore] (a failed sighting dial's backoff), since its hit could earn nothing.
     */
    fun scanWaitMs(
        now: Long,
        lastStartAt: Long?,
        notBefore: Long = 0L,
    ): Long {
        val gap = if (lastStartAt == null) 0L else lastStartAt + SCAN_START_GAP_MS - now
        return maxOf(gap, notBefore - now, 0L)
    }

    /**
     * Whether [address] can be followed. A malformed one cannot; nor can a random address that is not static (a
     * resolvable or non-resolvable private address, whose top two bits are not `11`) on a puck that is not [bonded]:
     * it changes, and only a bond's IRK lets the stack follow it.
     */
    fun addressUsable(
        address: String,
        addressType: Int?,
        bonded: Boolean,
    ): Boolean {
        val octets = address.split(':')
        if (octets.size != OCTETS || octets.any { it.length != 2 || it.toIntOrNull(HEX) == null }) return false
        if (addressType != ADDRESS_TYPE_RANDOM || bonded) return true
        return octets[0].toInt(HEX) shr RANDOM_KIND_SHIFT == STATIC_RANDOM
    }

    /**
     * What a sighting scan for [device] filters on (ADR 2026-12.9f2t; filters in one scan are ORed, and every hit's
     * address is checked in the callback). A public puck: its address, the whole identity. A random one: its family's
     * advertised service, since the public `ScanFilter.setDeviceAddress(String)` names the address public. An unknown
     * type (every chooser result below API 35, and the debug bridge): both, so a public puck that advertises no known
     * service is still heard. An unknown family ([PttProfiles.AUTO]): every family's service.
     */
    fun sightPlan(device: PttDeviceRef): SightPlan {
        if (device.addressType == ADDRESS_TYPE_PUBLIC) return SightPlan(byAddress = true, services = emptyList())
        val services = PttProfiles.byName(device.profile)?.let { listOf(it.service) } ?: PttProfiles.ALL.map { it.service }
        return SightPlan(byAddress = device.addressType != ADDRESS_TYPE_RANDOM, services = services)
    }

    /** A sighting scan's filters: the address when [byAddress], and one filter per entry of [services]. */
    data class SightPlan(
        val byAddress: Boolean,
        val services: List<UUID>,
    ) {
        /** For the scan's log line. */
        val label: String
            get() =
                when {
                    byAddress && services.isNotEmpty() -> "address+service"
                    byAddress -> "address"
                    else -> "service"
                }
    }

    /** [device] with its address in the upper case `BluetoothAdapter.getRemoteDevice` demands (`MacAddress` prints lower). */
    fun normalized(device: PttDeviceRef): PttDeviceRef = device.copy(address = device.address.uppercase(Locale.ROOT))

    /** The address as a log line may carry it: the last two octets at most. */
    fun tail(address: String): String = "…" + address.takeLast(TAIL_CHARS)

    private const val TAIL_CHARS = 5
}

/**
 * Turns one dial's [PttLinkItem]s into the seam's [PttButtonEvent]s, in order. Everything before the subscribe is held
 * and handed on after [PttButtonEvent.LinkUp], so the press that woke the puck (its state notify, which can beat the
 * CCCD write's own callback) never lands before the link is up. A notify passes as its press; the state read after the
 * subscribe adds a [PttButtonEvent.Down] only when the link has not already reported the button down (the read and the
 * subscribe's state notify often say the same), and never an up: an up the read saw has been, or will be, notified. A
 * disconnect ends it, with [PttButtonEvent.LinkLost] only if [PttButtonEvent.LinkUp] went out. One instance per dial,
 * one consumer.
 */
internal class PttEventOrder {
    private var up = false

    /** True once a [PttLinkItem.Disconnected] was taken; nothing after it is handed on. */
    var ended = false
        private set

    private var down = false
    private val held = ArrayList<PttLinkItem>()

    fun take(item: PttLinkItem): List<PttButtonEvent> {
        if (ended) return emptyList()
        return when (item) {
            is PttLinkItem.Disconnected -> {
                ended = true
                held.clear()
                if (up) listOf(PttButtonEvent.LinkLost(item.atMs)) else emptyList()
            }

            is PttLinkItem.Subscribed -> {
                if (up) return emptyList()
                up = true
                val out = mutableListOf<PttButtonEvent>(PttButtonEvent.LinkUp(item.atMs))
                held.forEach { out += pass(it) }
                held.clear()
                out
            }

            else -> {
                if (up) {
                    pass(item)
                } else {
                    held += item
                    emptyList()
                }
            }
        }
    }

    private fun pass(item: PttLinkItem): List<PttButtonEvent> =
        when (item) {
            is PttLinkItem.Notified -> {
                listOf(event(item.press, item.atMs))
            }

            is PttLinkItem.StateRead -> {
                if (item.press == PttPress.Down && !down) listOf(event(PttPress.Down, item.atMs)) else emptyList()
            }

            else -> {
                emptyList()
            }
        }

    private fun event(
        press: PttPress,
        atMs: Long,
    ): PttButtonEvent =
        when (press) {
            PttPress.Down -> {
                down = true
                PttButtonEvent.Down(atMs)
            }

            PttPress.Up -> {
                down = false
                PttButtonEvent.Up(atMs)
            }

            is PttPress.Other -> {
                PttButtonEvent.Other(atMs, press.code)
            }
        }
}
