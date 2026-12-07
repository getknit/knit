package app.getknit.knit.mesh.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Coarse Bluetooth-audio state, ordered by how much of the shared radio it plausibly consumes. */
enum class BtAudioState {
    Idle,
    Connected,
    Streaming,

    /**
     * Call audio on a Bluetooth headset: HFP's SCO link, or LE Audio's call audio (#362). Any call reads so, a cellular
     * call on the headset included, and that is wanted: the air SCO takes is the same whoever placed the call.
     */
    Call,
    ;

    /**
     * Whether this state contends the radio for the Bluetooth plane's **own** back-offs — the scan floor, the hunt's
     * ban, the link boost and the side scan's LowPower: A2DP [Streaming] or [Call] audio (#362). Not
     * `MeshTransport.radioContended`, which stays [Streaming] alone (ADR 2026-10.486r's ICM rule).
     */
    val contends: Boolean get() = this == Streaming || this == Call

    companion object {
        /**
         * The audio state from what the monitor knows: [Call] while a call's audio runs over a Bluetooth headset
         * ([call], checked first: SCO and LE Audio call audio need no A2DP at all); streaming while A2DP reports
         * [playing], or while a Bluetooth output is present ([btOutputPresent]) and music plays ([musicActive], read only
         * then: the A2DP playing edge can be missed when the monitor starts mid-stream); connected while A2DP is
         * [connected] or a Bluetooth output is present; else idle.
         */
        internal fun of(
            call: Boolean,
            playing: Boolean,
            connected: Boolean,
            btOutputPresent: Boolean,
            musicActive: () -> Boolean,
        ): BtAudioState =
            when {
                call -> Call
                playing || (btOutputPresent && musicActive()) -> Streaming
                connected || btOutputPresent -> Connected
                else -> Idle
            }
    }
}

/**
 * Observes Bluetooth audio on this device: A2DP media and a call's audio on a headset. On phones the Bluetooth and
 * 2.4 GHz Wi-Fi front-end is shared: a second L2CAP connect fails while music plays to a speaker, and under HFP's SCO
 * the mesh's links stalled 5–7 s in about one walkie burst in three (#362, the 2026-11-25 group-walkie trial), while
 * this monitor, which then knew only A2DP, read `contended=false`.
 *
 * Two views, and they differ on purpose:
 *  - [contended] — A2DP [BtAudioState.Streaming] or [BtAudioState.Call]: what the Bluetooth plane's own back-offs read
 *    (the scan floor, the hunt's ban, the link boost, the side scan's LowPower), so Knit adds less 2.4 GHz load of its
 *    own while audio holds the air. It cannot take SCO's own share back.
 *  - [streaming] — A2DP [BtAudioState.Streaming] alone: `MeshTransport.radioContended`, which feeds the Wi-Fi Aware
 *    plane's ICM rule (ADR 2026-10.486r) and the Diagnostics flag. What ICM does under SCO is that plane's decision.
 *
 * Signals, best-first:
 *  1. The A2DP profile proxy plus its [BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED] /
 *     [BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED] broadcasts — the latter is the "actively streaming" edge.
 *  2. Fallback for the app-started-mid-stream case (the playing broadcast may have already fired): a
 *     Bluetooth-typed [AudioManager] output device plus [AudioManager.isMusicActive].
 *  3. HFP's SCO: [BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED], and the HEADSET proxy read again on each edge, when the
 *     proxy connects and on [refresh] (a monitor started mid-call), so a second HFP device is never lost to one boolean.
 *  4. API 31+: the communication device ([AudioManager.getCommunicationDevice]) is a SCO or LE Audio headset while the
 *     mode is a call's, which is how LE Audio's call audio shows (it has no SCO and no A2DP).
 *
 * Needs `BLUETOOTH_CONNECT` (granted at onboarding); the Bluetooth calls are [SuppressLint] "MissingPermission"
 * like the transport, which self-degrades if the permission is absent. **The receivers are exported, and must stay
 * so:** the A2DP and headset broadcasts are sent by the Bluetooth app (`com.android.bluetooth`, uid 1002), not by
 * `system_server`, and a `RECEIVER_NOT_EXPORTED` receiver hears only root, `system_server` and its own app — the
 * transport's ACL receiver never fired once registered that way (9utz). Each action is protected, so no app can forge
 * one. The headset receiver is registered apart, so a ROM that refuses it costs only the SCO signal.
 */
@SuppressLint("MissingPermission")
class BluetoothAudioMonitor(
    context: Context,
    private val adapter: BluetoothAdapter?,
    private val log: (String) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)

    private val _state = MutableStateFlow(BtAudioState.Idle)
    val state: StateFlow<BtAudioState> = _state.asStateFlow()

    private val _contended = MutableStateFlow(false)

    /** [BtAudioState.contends]: A2DP streaming or call audio. The Bluetooth plane's own back-offs read this. */
    val contended: StateFlow<Boolean> = _contended.asStateFlow()

    private val _streaming = MutableStateFlow(false)

    /** A2DP streaming alone: `MeshTransport.radioContended` (ICM, ADR 2026-10.486r; the Diagnostics flag). */
    val streaming: StateFlow<Boolean> = _streaming.asStateFlow()

    // Latched from the proxies + broadcasts (written on the main thread, read in recompute).
    @Volatile private var a2dpProxy: BluetoothProfile? = null

    @Volatile private var headsetProxy: BluetoothHeadset? = null

    @Volatile private var connected = false

    @Volatile private var playing = false

    @Volatile private var sco = false

    @Volatile private var registered = false

    private var a2dpRegistered = false
    private var headsetRegistered = false
    private var callWatch: CallDeviceWatch? = null

    private val profileListener =
        object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(
                profile: Int,
                proxy: BluetoothProfile,
            ) {
                // A proxy that lands after stop() is let go at once rather than leaked.
                if (!registered) {
                    val _ = runCatching { adapter?.closeProfileProxy(profile, proxy) }
                    return
                }
                when (profile) {
                    BluetoothProfile.A2DP -> {
                        a2dpProxy = proxy
                        connected = runCatching { proxy.connectedDevices.isNotEmpty() }.getOrDefault(false)
                        recompute("a2dpProxy")
                    }

                    BluetoothProfile.HEADSET -> {
                        val headset = proxy as? BluetoothHeadset ?: return
                        synchronized(this@BluetoothAudioMonitor) {
                            headsetProxy = headset
                            headsetAudio()?.let { sco = it }
                            recompute("headsetProxy")
                        }
                    }
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                when (profile) {
                    BluetoothProfile.A2DP -> {
                        a2dpProxy = null
                        connected = false
                        playing = false
                        recompute("a2dpProxyGone")
                    }

                    BluetoothProfile.HEADSET -> {
                        headsetProxy = null
                        sco = false
                        recompute("headsetProxyGone")
                    }
                }
            }
        }

    private val a2dpReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                ctx: Context,
                intent: Intent,
            ) {
                when (intent.action) {
                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                        val st = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
                        connected = st == BluetoothProfile.STATE_CONNECTED
                        if (!connected) playing = false
                        recompute("conn=$st")
                    }

                    BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED -> {
                        val st = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothA2dp.STATE_NOT_PLAYING)
                        playing = st == BluetoothA2dp.STATE_PLAYING
                        recompute("play=$st")
                    }
                }
            }
        }

    private val headsetReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                ctx: Context,
                intent: Intent,
            ) {
                if (intent.action != BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED) return
                val st = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothHeadset.STATE_AUDIO_DISCONNECTED)
                // CONNECTING (and anything newer) keeps the last value: HFP's codec fallback walks
                // CONNECTING → DISCONNECTED → CONNECTED, and a connecting SCO is not yet on air.
                if (st != BluetoothHeadset.STATE_AUDIO_CONNECTED && st != BluetoothHeadset.STATE_AUDIO_DISCONNECTED) return
                val gone = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                // Under the monitor's lock, so a poll's proxy read in [refresh] cannot land after this edge and undo it.
                synchronized(this@BluetoothAudioMonitor) {
                    // Another headset may still carry a call's audio: ask the proxy about every device but the one that
                    // just went, whose own state the proxy may not have caught up with yet.
                    sco = st == BluetoothHeadset.STATE_AUDIO_CONNECTED || headsetAudio(except = gone) == true
                    recompute("sco=$st")
                }
            }
        }

    fun start() {
        if (registered) return
        registered = true
        val a2dpProxyAsked =
            runCatching {
                adapter?.getProfileProxy(appContext, profileListener, BluetoothProfile.A2DP) == true
            }.getOrDefault(false)
        val headsetProxyAsked =
            runCatching {
                adapter?.getProfileProxy(appContext, profileListener, BluetoothProfile.HEADSET) == true
            }.getOrDefault(false)
        val a2dpFilter =
            IntentFilter().apply {
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED)
            }
        // Exported: the Bluetooth app (uid 1002) sends these, not system_server (see the class KDoc).
        a2dpRegistered =
            runCatching {
                ContextCompat.registerReceiver(appContext, a2dpReceiver, a2dpFilter, ContextCompat.RECEIVER_EXPORTED)
            }.onFailure { log("bt-audio a2dp receiver not registered: ${it.message}") }.isSuccess
        // Its own receiver and its own guard: a refusal here costs only the SCO edge (the proxy reads still run).
        headsetRegistered =
            runCatching {
                ContextCompat.registerReceiver(
                    appContext,
                    headsetReceiver,
                    IntentFilter(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED),
                    ContextCompat.RECEIVER_EXPORTED,
                )
            }.onFailure { log("bt-audio headset receiver not registered: ${it.message}") }.isSuccess
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            callWatch = audioManager?.let { am -> CallDeviceWatch(am, appContext) { why -> recompute(why) }.also { it.start() } }
        }
        recompute("start(a2dp=$a2dpProxyAsked headset=$headsetProxyAsked)")
    }

    fun stop() {
        if (!registered) return
        registered = false
        if (a2dpRegistered) {
            val _ = runCatching { appContext.unregisterReceiver(a2dpReceiver) }
        }
        if (headsetRegistered) {
            val _ = runCatching { appContext.unregisterReceiver(headsetReceiver) }
        }
        a2dpRegistered = false
        headsetRegistered = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) callWatch?.stop()
        callWatch = null
        a2dpProxy?.let { p -> val _ = runCatching { adapter?.closeProfileProxy(BluetoothProfile.A2DP, p) } }
        headsetProxy?.let { p -> val _ = runCatching { adapter?.closeProfileProxy(BluetoothProfile.HEADSET, p) } }
        a2dpProxy = null
        headsetProxy = null
        connected = false
        playing = false
        sco = false
    }

    /**
     * Re-evaluate against the live state: the A2DP playing edge can be missed when we start mid-stream, and so can a
     * SCO edge when we start mid-call, so the HEADSET proxy is read again too.
     */
    @Synchronized
    fun refresh() {
        headsetAudio()?.let { sco = it }
        recompute("poll")
    }

    // Synchronized: the receivers, the proxy and the AudioManager listeners call this on the main thread, [refresh] on
    // the transport's scope (its diag loop). [state], [contended] and [streaming] all move from the one `next`. A
    // proxy read of SCO and its write happen under the same lock ([refresh], the headset edge), so neither undoes the
    // other.
    @Synchronized
    private fun recompute(why: String) {
        val next = BtAudioState.of(sco || leCallAudio(), playing, connected, btAudioOutputPresent(), ::musicActive)
        if (_state.value != next) {
            _state.value = next
            _contended.value = next.contends
            _streaming.value = next == BtAudioState.Streaming
            log("bt-audio -> $next ($why)")
        }
    }

    /**
     * Whether any HEADSET device but [except] has SCO audio up, from the proxy; null while there is no proxy or it
     * refuses the read (no `BLUETOOTH_CONNECT`), so the caller keeps what the broadcasts said.
     */
    private fun headsetAudio(except: BluetoothDevice? = null): Boolean? {
        val headset = headsetProxy ?: return null
        return runCatching { headset.connectedDevices.any { it != except && headset.isAudioConnected(it) } }.getOrNull()
    }

    /** API 31+: a call's mode with a SCO or LE Audio headset as the communication device (LE Audio has no SCO edge). */
    private fun leCallAudio(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val am = audioManager ?: return false
        return runCatching { CallDeviceWatch.callOnHeadset(am) }.getOrDefault(false)
    }

    private fun musicActive(): Boolean = runCatching { audioManager?.isMusicActive == true }.getOrDefault(false)

    private fun btAudioOutputPresent(): Boolean {
        val am = audioManager ?: return false
        val devices = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return false
        return devices.any { it.type in BT_OUTPUT_TYPES }
    }

    /**
     * API 31+: the communication device and the audio mode's listeners, on the main executor, kept in a class of their own
     * so nothing on API 29/30 resolves their types. Either edge re-evaluates the state.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    // Plain constructor parameters and body vals, not constructor properties: lint's Analysis API crashed on the latter
    // here (KotlinIllegalArgumentExceptionWithAttachments in ExperimentalDetector).
    private class CallDeviceWatch(
        audioManager: AudioManager,
        appContext: Context,
        onChange: (String) -> Unit,
    ) {
        private val am = audioManager
        private val main = appContext.mainExecutor
        private val deviceListener = AudioManager.OnCommunicationDeviceChangedListener { onChange("comm=${it?.type}") }
        private val modeListener = AudioManager.OnModeChangedListener { onChange("mode=$it") }
        private var deviceAdded = false
        private var modeAdded = false

        fun start() {
            deviceAdded = runCatching { am.addOnCommunicationDeviceChangedListener(main, deviceListener) }.isSuccess
            modeAdded = runCatching { am.addOnModeChangedListener(main, modeListener) }.isSuccess
        }

        fun stop() {
            if (deviceAdded) {
                val _ = runCatching { am.removeOnCommunicationDeviceChangedListener(deviceListener) }
            }
            if (modeAdded) {
                val _ = runCatching { am.removeOnModeChangedListener(modeListener) }
            }
            deviceAdded = false
            modeAdded = false
        }

        companion object {
            private val CALL_MODES = setOf(AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)
            private val CALL_DEVICE_TYPES = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)

            fun callOnHeadset(am: AudioManager): Boolean = am.mode in CALL_MODES && am.communicationDevice?.type in CALL_DEVICE_TYPES
        }
    }

    private companion object {
        // TYPE_BLE_HEADSET/TYPE_BLE_SPEAKER are API 31 but compile-time-inlined ints; on pre-31 they simply
        // never match a device type, so this is safe on minSdk 29. @SuppressLint silences the InlinedApi note.
        @SuppressLint("InlinedApi")
        val BT_OUTPUT_TYPES =
            setOf(
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
            )
    }
}
