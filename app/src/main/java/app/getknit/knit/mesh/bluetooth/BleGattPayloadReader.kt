package app.getknit.knit.mesh.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import app.getknit.knit.mesh.power.ElapsedWait
import kotlinx.coroutines.CompletableDeferred

/**
 * Reads the [BleAdvertPayload] a peer serves over GATT (companion change A3): the value of [DoorbellPolicy.PAYLOAD_UUID]
 * in a `0xFE30` service, which a foreground iPhone lists in its advert in place of the service data it cannot
 * advertise (knit-ios ADR 2026-09.xzpt). [GattPayloads] decides whom to read and when; this does one read.
 *
 * `connectGatt(TRANSPORT_LE)` → attach → `discoverServices` → the payload characteristic, searched for in every `0xFE30`
 * service ([DoorbellPolicy.characteristicIn]): a clear iPhone serves it beside the doorbell in one, a blinding one in a
 * service of its own beside the doorbell's (knit-ios ADR 2026-11.prsp) → `readCharacteristic` → [BleAdvertPayload.parse].
 * A blinded value (a tag in bytes 1–16, ADR 2026-11.89gg) is a payload like a clear one, and the transport sights it as
 * a blinded form; one whose tag lacks the prefix is a stranger of its own phase ([PHASE_MALFORMED_BLINDED]), as
 * [BleAdvertPayload.parse] drops a malformed blinded advert. Each read discovers afresh on a client of its own, so no
 * handle found before a rotation is ever reused. There is no ACL to the peer yet, so
 * unlike [BleDoorbell]'s 2 s attach the read *is* a dial, and the whole of it gets [timeoutMs]. No `requestMtu`: the
 * value is 24 bytes, and at the default MTU of 23 the stack fetches its last two with a Read Blob on its own (asking
 * for an MTU races the SMP handshake on a Pixel — `MeshtasticGatt`'s settle). The client is closed after every read,
 * whatever it found: the L2CAP dial that follows makes its own ACL.
 *
 * [BleConnectArbiter] is held for the read, so both scans pause for it as they do for a board dial, and the transport
 * holds every dial back until it ends. So [timeoutMs] is counted on the elapsed clock: a read left hanging while the
 * phone slept frees the radio in wall time, not after 12 s of awake time (ADR 2026-10.pj9w, #127). Callbacks arrive
 * on a binder thread; each read has its own [Client], whose deferreds are made before the calls that complete them.
 *
 * Device-verified only — there is no host GATT stack — like [BleDoorbell] and `MeshtasticGatt`; the rules it serves
 * are [GattPayloads]', which are JVM-tested.
 */
@SuppressLint("MissingPermission")
internal class BleGattPayloadReader(
    private val context: Context,
    private val arbiter: BleConnectArbiter,
    private val elapsedWait: ElapsedWait,
    private val timeoutMs: Long = GattPayloads.READ_TIMEOUT_MS,
) {
    /** How a read ended, and at which phase when it did not find a payload (for the log line). */
    data class Result(
        val outcome: GattPayloads.Outcome,
        val phase: String? = null,
    ) {
        /** Whether the peer was connected, so the read held one of the stack's GATT table entries. */
        val connected: Boolean get() = outcome !is GattPayloads.Outcome.Failed || phase?.substringAfter('@') in CONNECTED_PHASES
    }

    suspend fun read(device: BluetoothDevice): Result {
        arbiter.begin(ARBITER_TAG)
        val client = Client(device)
        return try {
            elapsedWait.runWithin(timeoutMs) { client.read() } ?: Result(GattPayloads.Outcome.Failed, "timeout@${client.phase}")
        } finally {
            client.close()
            arbiter.end(ARBITER_TAG)
        }
    }

    /** One GATT client, from its connect to its close; the callbacks complete what [read] awaits. */
    private inner class Client(
        private val device: BluetoothDevice,
    ) : BluetoothGattCallback() {
        @Volatile
        private var gatt: BluetoothGatt? = null

        private val connected = CompletableDeferred<Boolean>()
        private val discovered = CompletableDeferred<Boolean>()
        private val value = CompletableDeferred<ByteArray?>()

        /** Where the read stands, for a timeout's log line. */
        @Volatile
        var phase = "connect"
            private set

        @Suppress("DEPRECATION", "ReturnCount") // `DEPRECATION`: see BleDoorbell.Client.open; one return per phase
        suspend fun read(): Result {
            gatt = runCatching { device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE) }.getOrNull()
                ?: return failed("connectGatt")
            if (!connected.await()) return failed("connect")
            phase = "discover"
            if (runCatching { gatt?.discoverServices() }.getOrNull() != true || !discovered.await()) return failed("discover")
            val services = runCatching { gatt?.services }.getOrNull().orEmpty()
            if (!DoorbellPolicy.servesKnit(services) { it.uuid }) return stranger("service")
            val ch =
                DoorbellPolicy.characteristicIn(services, { it.uuid }, { it.getCharacteristic(DoorbellPolicy.PAYLOAD_UUID) })
                    ?: return stranger("characteristic")
            phase = "read"
            if (runCatching { gatt?.readCharacteristic(ch) }.getOrNull() != true) return failed("read")
            val bytes = value.await() ?: return failed("read")
            // A blinded value whose tag lacks the prefix: counted apart (BleBlindDrop.GATT_BLINDED), as an advert's is.
            if (BleAdvertPayload.isMalformedBlinded(bytes)) return stranger(PHASE_MALFORMED_BLINDED)
            val payload = BleAdvertPayload.parse(bytes) ?: return stranger("value")
            return Result(GattPayloads.Outcome.Read(payload))
        }

        private fun failed(phase: String) = Result(GattPayloads.Outcome.Failed, phase)

        private fun stranger(phase: String) = Result(GattPayloads.Outcome.Stranger, phase)

        fun close() {
            val g = gatt ?: return
            gatt = null
            // disconnect() cancels a dial still out or drops the link the read made; close() unregisters the client.
            // The adapter may be off and the service unbound, so neither may throw out of here.
            val _ = runCatching { g.disconnect() }
            val _ = runCatching { g.close() }
        }

        override fun onConnectionStateChange(
            g: BluetoothGatt,
            status: Int,
            newState: Int,
        ) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connected.complete(true)
                }

                // A refused or dropped connection, before or during the read: every step still waiting fails.
                BluetoothProfile.STATE_DISCONNECTED -> {
                    connected.complete(false)
                    discovered.complete(false)
                    value.complete(null)
                }
            }
        }

        override fun onServicesDiscovered(
            g: BluetoothGatt,
            status: Int,
        ) {
            discovered.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        // API 33+ read; the deprecated form below covers 29–32.
        override fun onCharacteristicRead(
            g: BluetoothGatt,
            ch: BluetoothGattCharacteristic,
            bytes: ByteArray,
            status: Int,
        ) {
            value.complete(bytes.takeIf { status == BluetoothGatt.GATT_SUCCESS })
        }

        @Deprecated("Pre-33 signature", ReplaceWith(""))
        override fun onCharacteristicRead(
            g: BluetoothGatt,
            ch: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                value.complete(ch.value?.takeIf { status == BluetoothGatt.GATT_SUCCESS })
            }
        }
    }

    companion object {
        private const val ARBITER_TAG = "gatt-read"

        // A read that failed in one of these had connected; "connect", "connectGatt" and a throw had not.
        private val CONNECTED_PHASES = setOf("discover", "read")

        /**
         * The phase of a [GattPayloads.Outcome.Stranger] whose value said [BleAdvertPayload.FLAG_BLINDED] with bytes 1–16
         * lacking the tag prefix ([BleAdvertPayload.isMalformedBlinded]): counted apart, as `GATT_BLINDED` (ADR 2026-11.89gg).
         * A well-formed blinded value is a payload, never a stranger.
         */
        const val PHASE_MALFORMED_BLINDED = "malformed-blinded"
    }
}
