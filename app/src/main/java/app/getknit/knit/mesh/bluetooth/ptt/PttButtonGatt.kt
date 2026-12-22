package app.getknit.knit.mesh.bluetooth.ptt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import app.getknit.knit.mesh.bluetooth.AclDropWatch
import app.getknit.knit.mesh.bluetooth.BleConnectArbiter
import app.getknit.knit.mesh.bluetooth.BleSlotReserve
import app.getknit.knit.mesh.bluetooth.BoardGatt
import app.getknit.knit.mesh.bluetooth.LinkParams
import app.getknit.knit.mesh.lora.BondState
import app.getknit.knit.mesh.lora.GattResult
import app.getknit.knit.mesh.power.ElapsedWait
import app.getknit.knit.ptt.PttDeviceRef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Builds the PTT button link (GitHub #71): one [PttLinkSession] over one [PttButtonGatt]. Make one per process and keep
 * it: the core registers an adapter-state receiver for its life. [scope] runs the session's loop (a supervisor scope off
 * the main thread); [clock] is `elapsedRealtime`, which every event's `atMs` reads. Koin-free; the app's wiring calls it.
 */
internal fun pttButtonLink(
    context: Context,
    arbiter: BleConnectArbiter,
    scope: CoroutineScope,
    slots: BleSlotReserve,
    clock: () -> Long = SystemClock::elapsedRealtime,
): PttLinkSession =
    PttLinkSession(
        dialer = PttButtonGatt(context, arbiter, clock),
        scope = scope,
        clock = clock,
        sdkInt = Build.VERSION.SDK_INT,
        slots = slots,
        log = { Log.i(TAG, it) },
    )

private const val TAG = "PttButton"

/**
 * The [PttDialer] for a BLE push-to-talk puck, through the shared [BoardGatt] core: the only `android.bluetooth.*`
 * importer for the button. Its decisions live in [PttLinkPolicy], [PttProfiles] and [PttLinkSession], which are
 * JVM-tested; this class wires them to the stack, and its GATT behaviour is device-verified only (P9 + BS-PTT).
 *
 * What is the button's here, against the core's other kinds:
 * - **No MTU exchange.** A button value is one or two bytes, and an exchange is one more op that can race a bonded
 *   puck's SMP (b407293d); the default 23 carries everything.
 * - **The arbiter (`ptt-dial`) covers connect and setup only.** A direct dial holds it for its window and the setup;
 *   a background registration takes it once the puck has connected, for the setup. Never while waiting for the puck.
 * - **Every setup op is bounded**: discovery [DISCOVER_TIMEOUT_MS], subscribe [SUBSCRIBE_TIMEOUT_MS], each read
 *   [READ_TIMEOUT_MS].
 * - **The binder thread only decodes and `trySend`s** into the session's unlimited inbox: every notify, the state read's
 *   value (through [BoardGatt.Route.onRead], so it is ordered against the notifies) and the disconnect.
 * - **Low power.** `CONNECTION_PRIORITY_LOW_POWER` (100–125 ms interval) is asked after setup and again by the session
 *   a few seconds later: a press waits at most about one interval, and the coin cell is spared. Every settled update is
 *   handed to the session ([PttOpenLink.linkParams]), which asks again, a few times at most, when the puck's own request
 *   left the link too sparse to survive idle (ADR 2026-12.9f2t, the 2026-12-22 amendment).
 * - **The address type.** On API 33+ a known public or random type is dialled with `getRemoteLeDevice`, so the stack
 *   never guesses public for a puck it has not scanned this adapter session.
 * - **Bonds.** Nothing here bonds. A puck armed bonded must still be bonded at every connect, else it is
 *   [PttDialEnd.NeedsPairing] before any op (the security design pass: an unbonded link to an address that was bonded is
 *   a clone or a puck that lost its keys).
 * - **Drops.** The armed puck's ACL edges feed an [AclDropWatch] ([watch]), so a connection the stack drops with its GATT
 *   table full ends the dial; the first edge of a run also takes a [WAKE_MS] wake lock ([PttWakeOnce]).
 */
@SuppressLint("MissingPermission")
internal class PttButtonGatt(
    context: Context,
    private val arbiter: BleConnectArbiter,
    private val clock: () -> Long,
) : PttDialer {
    private val core = BoardGatt(context, arbiter, SPEC)
    private val elapsedWait = ElapsedWait(clock)
    private val live: MutableSet<ButtonChannel> = ConcurrentHashMap.newKeySet()
    private val drops = AclDropWatch(clock, awake = SystemClock::uptimeMillis)
    private val wakeOnce = PttWakeOnce()
    private val wakeLock =
        context
            .getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG)
            ?.apply { setReferenceCounted(false) }

    // Written under the session's lock (arm and disarm).
    private var edges: AutoCloseable? = null

    override val adapterOn: StateFlow<Boolean> = core.adapterOn
    override val adapterOnEdges: StateFlow<Long> = core.adapterOnEdges
    override val connectBusy: StateFlow<Boolean> get() = arbiter.busy

    override fun bonded(address: String): Boolean =
        try {
            core.bondState(address) == BondState.BONDED
        } catch (
            @Suppress("SwallowedException") e: IllegalArgumentException, // a malformed address is bonded to nothing
        ) {
            false
        }

    override fun watch(address: String?) {
        edges?.close()
        edges =
            address?.let {
                core.watchAcl(it) { up ->
                    val taken = drops.edge(up)
                    if (taken == AclDropWatch.Edge.EVIDENCE && wakeOnce.take(clock())) {
                        val _ = runCatching { wakeLock?.acquire(WAKE_MS) }
                    }
                    Log.i(TAG, "ptt ${PttLinkPolicy.tail(it)} acl ${if (up) "up" else "down"} (${taken.name.lowercase()})")
                }
            }
        if (address == null) dropRunOver()
    }

    override fun dropRunOver() {
        wakeOnce.over()
        val _ = runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
    }

    override fun closeAll() {
        live.toList().forEach { it.close() }
    }

    override suspend fun dial(
        device: PttDeviceRef,
        request: PttDialRequest,
        inbox: SendChannel<PttLinkItem>,
        onConnected: () -> Unit,
    ): PttDialEnd {
        val remote =
            try {
                remoteFor(device.address, request.leAddressType)
            } catch (
                @Suppress("SwallowedException") e: IllegalArgumentException, // a malformed address or a type it refuses
            ) {
                return PttDialEnd.Unsupported
            } ?: return PttDialEnd.NoHardware
        if (!core.adapterEnabled()) return PttDialEnd.AdapterOff
        val direct = request.mode == PttDialMode.DIRECT
        // A direct dial holds the arbiter from the connect; a background one takes it once the puck is here, for the
        // setup. Either lets it go early when the setup waits on the user's pairing consent.
        val held = if (direct) core.hold(ARBITER_TAG) else null
        try {
            return core.connect(
                device = remote,
                autoConnect = !direct,
                timeoutMs = request.windowMs,
                channel = { link -> ButtonChannel(link, inbox).also { live += it } },
                outcomes = OUTCOMES,
                drops = drops,
            ) { channel ->
                onConnected()
                val hold = held ?: core.hold(ARBITER_TAG)
                try {
                    setup(device, request, channel, hold)
                } finally {
                    hold.release()
                }
            }
        } finally {
            held?.release()
        }
    }

    private fun remoteFor(
        address: String,
        leAddressType: Int?,
    ): BluetoothDevice? =
        if (leAddressType != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            core.remoteLeDevice(address, leAddressType)
        } else {
            core.remoteDevice(address)
        }

    private suspend fun setup(
        device: PttDeviceRef,
        request: PttDialRequest,
        channel: ButtonChannel,
        hold: BoardGatt.Hold,
    ): PttDialEnd {
        val link = channel.link
        if (request.requireBond && !bonded(device.address)) return PttDialEnd.NeedsPairing(PttLinkPolicy.STATUS_BOND_LOST)
        if (!link.discover()) return PttDialEnd.SetupFailed("discover", -1)
        val profile = PttProfiles.forServices(link.serviceUuids(), device.profile) ?: return PttDialEnd.ServiceAbsent
        val button =
            link
                .service(profile.service)
                ?.getCharacteristic(profile.button)
                ?.takeIf { it.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 }
                ?: return PttDialEnd.ServiceAbsent
        channel.profile = profile
        subscribe(device, link, button, hold)?.let { return it }
        channel.subscribed()
        // From here the dial opens whatever the reads say: the link is up and its end comes through the inbox.
        if (button.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
            // The value arrives through onRead, in order with the notifies; the op's result is only whether it came.
            val read = link.op("read state", READ_TIMEOUT_MS) { link.read(button) }
            if (read !is GattResult.Ok) Log.i(TAG, "ptt state read $read")
        }
        val battery = readBattery(channel, profile)
        Log.i(TAG, "ptt low-power ask requested=${channel.lowPower()}")
        return PttDialEnd.Opened(channel, profile.name, battery)
    }

    /** Subscribes to [button]: null once on, else how the dial ends. */
    private suspend fun subscribe(
        device: PttDeviceRef,
        link: BoardGatt.Link,
        button: BluetoothGattCharacteristic,
        hold: BoardGatt.Hold,
    ): PttDialEnd? {
        var subscribed = link.op("subscribe", SUBSCRIBE_TIMEOUT_MS) { link.enableNotifications(button, PttProfiles.CCCD) }
        // A CCCD that needs encryption makes the stack bond and retry the write (BluetoothGatt's auth retry), so the
        // callback waits on the system's pairing: closing now would abort that SMP mid-way. Let the arbiter go (no wait on
        // the user pauses the mesh scan), keep the link, and wait a bounded settle for the bond; one that completes gets
        // the subscribe asked again, any other end is the puck asking to pair, which a background redial would only ask
        // again.
        val gaveUp = subscribed == GattResult.Timeout || subscribed == GattResult.Closed
        if (gaveUp && bondState(device.address) == BondState.BONDING) {
            hold.release()
            Log.i(TAG, "ptt subscribe waits on a bond")
            if (settleBond(device.address) != BondState.BONDED) return PttDialEnd.NeedsPairing(PttLinkPolicy.STATUS_TIMEOUT)
            subscribed = link.op("subscribe", SUBSCRIBE_TIMEOUT_MS) { link.enableNotifications(button, PttProfiles.CCCD) }
        }
        return when (subscribed) {
            is GattResult.Ok -> {
                null
            }

            is GattResult.Failed -> {
                if (PttLinkPolicy.needsPairing(subscribed.status)) {
                    PttDialEnd.NeedsPairing(subscribed.status)
                } else {
                    PttDialEnd.SetupFailed("subscribe", subscribed.status)
                }
            }

            GattResult.Timeout -> {
                PttDialEnd.SetupFailed("subscribe", PttLinkPolicy.STATUS_TIMEOUT)
            }

            GattResult.Closed -> {
                PttDialEnd.SetupFailed("subscribe", PttLinkPolicy.STATUS_NOT_OPENED)
            }
        }
    }

    private fun bondState(address: String): BondState = core.bondState(address)

    /** The bond once it has left BONDING, polled on the elapsed clock for at most [BOND_SETTLE_MS]. */
    private suspend fun settleBond(address: String): BondState {
        val deadline = clock() + BOND_SETTLE_MS
        var bond = bondState(address)
        while (bond == BondState.BONDING && clock() < deadline) {
            elapsedWait.sleep(BOND_POLL_MS)
            bond = bondState(address)
        }
        return bond
    }

    /**
     * A sighting scan: low power, filtered in the controller. A public address is filtered on the address alone, the
     * whole identity. The public `ScanFilter.setDeviceAddress(String)` names the address public, and the typed form is
     * not in the public SDK, so a random or unknown-type puck is filtered on its profile's advertised service (the
     * BS-PTT advertises FFE0) and its address is checked here, in the callback; with no profile, the address filter
     * is the only one. The scanner is fetched afresh per scan (shape 3), and every start is the caller's to pace
     * ([PttLinkPolicy.SCAN_START_GAP_MS]).
     */
    override suspend fun sight(
        device: PttDeviceRef,
        windowMs: Long,
    ): PttSight {
        val scanner = core.leScanner() ?: return PttSight.REFUSED
        val filters =
            try {
                sightFilters(device)
            } catch (
                @Suppress("SwallowedException") e: IllegalArgumentException, // a malformed address: nothing to scan for
            ) {
                return PttSight.REFUSED
            }
        // For the trial: whether an address filter or the profile's service carried the scan (the FFE0-in-the-advert
        // question: a puck that puts its service only in the scan response is missed by a passive service filter).
        Log.i(TAG, "ptt sighting scan start filter=${if (byAddress(device)) "address" else "service"}")
        val outcome = CompletableDeferred<PttSight>()
        val callback =
            object : ScanCallback() {
                override fun onScanResult(
                    callbackType: Int,
                    result: ScanResult,
                ) {
                    if (isPuck(result)) outcome.complete(PttSight.HIT)
                }

                override fun onBatchScanResults(results: MutableList<ScanResult>) {
                    if (results.any(::isPuck)) outcome.complete(PttSight.HIT)
                }

                private fun isPuck(result: ScanResult): Boolean = result.device?.address.equals(device.address, ignoreCase = true)

                override fun onScanFailed(errorCode: Int) {
                    Log.i(TAG, "ptt sighting scan failed: $errorCode")
                    outcome.complete(PttSight.REFUSED)
                }
            }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
        val started =
            core.stackCall("startScan", false) {
                scanner.startScan(filters, settings, callback)
                true
            }
        if (!started) return PttSight.REFUSED
        try {
            return elapsedWait.runWithin(windowMs) { outcome.await() } ?: PttSight.MISSED
        } finally {
            core.stackCall("stopScan", Unit) { scanner.stopScan(callback) }
        }
    }

    private fun byAddress(device: PttDeviceRef): Boolean =
        device.addressType == PttLinkPolicy.ADDRESS_TYPE_PUBLIC || PttProfiles.byName(device.profile) == null

    private fun sightFilters(device: PttDeviceRef): List<ScanFilter> {
        val filter = ScanFilter.Builder()
        val service = PttProfiles.byName(device.profile)?.service
        if (byAddress(device) || service == null) {
            filter.setDeviceAddress(device.address)
        } else {
            filter.setServiceUuid(ParcelUuid(service))
        }
        return listOf(filter.build())
    }

    /** The Battery Service's level, else one beside the button (the BS-PTT serves both), else null. */
    private suspend fun readBattery(
        channel: ButtonChannel,
        profile: PttProfile,
    ): Int? {
        val link = channel.link
        val level =
            link.service(PttProfiles.BATTERY_SERVICE)?.getCharacteristic(PttProfiles.BATTERY_LEVEL)
                ?: link.service(profile.service)?.getCharacteristic(PttProfiles.BATTERY_LEVEL)
                ?: return null
        if (level.properties and BluetoothGattCharacteristic.PROPERTY_READ == 0) return null
        return when (val read = link.op("read battery", READ_TIMEOUT_MS) { link.read(level) }) {
            is GattResult.Ok -> PttProfiles.batteryPercent(read.value)
            else -> null
        }
    }

    /** One connection to the puck: the binder thread's half decodes and queues, and nothing else. */
    private inner class ButtonChannel(
        val link: BoardGatt.Link,
        private val inbox: SendChannel<PttLinkItem>,
    ) : BoardGatt.Route,
        PttOpenLink {
        @Volatile
        var profile: PttProfile? = null

        // Conflated: only the latest settled parameters matter, and one that lands before the session reads is kept.
        private val settled = Channel<LinkParams>(Channel.CONFLATED)

        override val linkParams: Flow<LinkParams> = settled.receiveAsFlow()

        fun subscribed() {
            inbox.trySend(PttLinkItem.Subscribed(clock()))
        }

        override fun completesWrite(characteristic: UUID): Boolean = false

        override fun completesDescriptorWrite(descriptor: UUID): Boolean = descriptor == PttProfiles.CCCD

        override fun completesRead(characteristic: UUID): Boolean =
            characteristic == profile?.button || characteristic == PttProfiles.BATTERY_LEVEL

        override fun onNotified(
            characteristic: UUID,
            value: ByteArray,
        ) {
            val p = profile ?: return
            if (characteristic == p.button) inbox.trySend(PttLinkItem.Notified(p.decode(value), clock()))
        }

        override fun onRead(
            characteristic: UUID,
            value: ByteArray,
        ) {
            val p = profile ?: return
            if (characteristic == p.button) inbox.trySend(PttLinkItem.StateRead(p.decode(value), clock()))
        }

        // The settled parameters, logged for the trial and handed to the session, which asks for LOW_POWER again when the
        // puck's own request left them too sparse (PttLinkPolicy.paramsTooSparse). LOW_POWER reads 100–125 ms and a 5 s
        // timeout on the P9 (Android 17) with latency 7; older stacks ask a lower latency. A failed update's numbers are
        // not the link's (dqvb), so only a successful one is handed on.
        override fun onLinkParams(
            params: LinkParams,
            ok: Boolean,
            status: Int,
        ) {
            val interval = params.intervalUs / US_PER_MS
            val line = "ptt conn params interval=${interval}ms latency=${params.latency} timeout=${params.timeoutMs}ms"
            Log.i(TAG, "$line ok=$ok status=$status")
            if (ok) settled.trySend(params)
        }

        override fun onDisconnected(status: Int) {
            inbox.trySend(PttLinkItem.Disconnected(status, clock()))
        }

        override fun lowPower(): Boolean = link.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)

        override fun close() {
            live -= this
            link.close()
        }
    }

    private companion object {
        const val ARBITER_TAG = "ptt-dial"

        // The most a drop, the mesh's answer and the next registration take; the lock is let go sooner when they are done.
        const val WAKE_MS = 30_000L
        const val WAKE_TAG = "knit:ptt-drop"

        const val DISCOVER_TIMEOUT_MS = 10_000L
        const val SUBSCRIBE_TIMEOUT_MS = 5_000L
        const val READ_TIMEOUT_MS = 3_000L

        // How long a subscribe that met the system's pairing waits for the bond, without the arbiter: the user reads a
        // dialog. MeshCore's subscribe gives the same consent 90 s; a puck's "just works" pairing needs far less.
        const val BOND_SETTLE_MS = 30_000L
        const val BOND_POLL_MS = 500L
        const val US_PER_MS = 1_000

        // The core's MTU numbers are never used: the button link makes no exchange (negotiateMtu is not called).
        const val ATT_DEFAULT_MTU = 23

        val SPEC =
            BoardGatt.Spec(
                tag = TAG,
                what = "ptt gatt",
                requestMtu = ATT_DEFAULT_MTU,
                minMtu = ATT_DEFAULT_MTU,
                settleMs = 0L,
                mtuRetryMs = 0L,
                mtuAttempts = 0,
                mtuTimeoutMs = 0L,
                discoverTimeoutMs = DISCOVER_TIMEOUT_MS,
                stackThrew = PttLinkPolicy.STATUS_STACK_THREW,
            )

        // A refusal is Refused, which the policy reads by how soon it came; only the window running out is TimedOut.
        val OUTCOMES =
            object : BoardGatt.Outcomes<PttDialEnd> {
                override fun notStarted(answered: Boolean): PttDialEnd = PttDialEnd.NotStarted

                override fun refused(status: Int): PttDialEnd = PttDialEnd.Refused(status)

                override val timedOut: PttDialEnd = PttDialEnd.TimedOut

                override val adapterOff: PttDialEnd = PttDialEnd.AdapterOff

                override val droppedByStack: PttDialEnd = PttDialEnd.DroppedByStack

                override fun keepsOpen(result: PttDialEnd): Boolean = result is PttDialEnd.Opened
            }
    }
}
