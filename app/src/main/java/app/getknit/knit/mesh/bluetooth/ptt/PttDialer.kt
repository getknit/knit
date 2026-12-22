package app.getknit.knit.mesh.bluetooth.ptt

import app.getknit.knit.mesh.bluetooth.LinkParams
import app.getknit.knit.ptt.PttDeviceRef
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/*
 * The seam between the PTT button's pure session ([PttLinkSession]) and its Android half ([PttButtonGatt]), so the
 * session's ordering and dial rules run on the JVM against a fake. Nothing here imports android.*.
 */

/** How a dial reaches the puck (ADR 2026-09.hp88's two modes). */
internal enum class PttDialMode {
    /** `autoConnect = false`: a high-duty connect for a short window, with the arbiter held. On arm and on a sighting. */
    DIRECT,

    /** `autoConnect = true`: the address on the controller's accept list at low duty, no arbiter until it connects. */
    BACKGROUND,
}

/**
 * One dial: its [mode], how long the connect may wait ([windowMs]), whether the puck must still be bonded
 * ([requireBond], true when it was bonded at arm), and the LE address type to dial with ([leAddressType], null to let
 * the stack look it up: API 29–32, or a type not known at association).
 */
internal data class PttDialRequest(
    val mode: PttDialMode,
    val windowMs: Long,
    val requireBond: Boolean,
    val leAddressType: Int?,
)

/** What the button's link handed the session, in the order the binder thread delivered it. */
internal sealed interface PttLinkItem {
    val atMs: Long

    /** The button's CCCD write succeeded: the link is up and the next press will be heard. */
    data class Subscribed(
        override val atMs: Long,
    ) : PttLinkItem

    /** A notify of the button characteristic, decoded. */
    data class Notified(
        val press: PttPress,
        override val atMs: Long,
    ) : PttLinkItem

    /** A read of the button characteristic after the subscribe, decoded: the state the puck is in. */
    data class StateRead(
        val press: PttPress,
        override val atMs: Long,
    ) : PttLinkItem

    /** The link went down, with the stack's status or one of [PttLinkPolicy]'s own. */
    data class Disconnected(
        val status: Int,
        override val atMs: Long,
    ) : PttLinkItem
}

/** An open, subscribed link to the puck. */
internal interface PttOpenLink {
    /** Asks for the low-power connection priority; false when the stack refused the ask. */
    fun lowPower(): Boolean

    /**
     * The parameters the link settled on: each successful update the stack reported since the connect,
     * conflated to the latest, so one that came before the session looked is still there. A failed update (`0x2A`) is
     * not one: its numbers are not the link's. Silent where the hidden `onConnectionUpdated` never fires.
     */
    val linkParams: Flow<LinkParams>

    /** Disconnects and unregisters the client. Idempotent. */
    fun close()
}

/** How one dial ended. */
internal sealed interface PttDialEnd {
    /** Subscribed; [link] is the session's to close. [battery] when the puck reported one. */
    class Opened(
        val link: PttOpenLink,
        val profile: String,
        val battery: Int?,
    ) : PttDialEnd

    /** The stack reported the link down before it was up, with its status. */
    data class Refused(
        val status: Int,
    ) : PttDialEnd

    /** The connect window ran out. */
    data object TimedOut : PttDialEnd

    data object AdapterOff : PttDialEnd

    /**
     * The stack took the puck's connection and dropped it with its 8-entry GATT table full (`AclDropWatch`): a background
     * registration it dropped is dead, and no callback says so. The address is fine, and so is the puck.
     */
    data object DroppedByStack : PttDialEnd

    /** `connectGatt` handed back no client. */
    data object NotStarted : PttDialEnd

    /** Connected, then a setup step failed: [phase] names it. */
    data class SetupFailed(
        val phase: String,
        val status: Int,
    ) : PttDialEnd

    /** Connected and discovered, but no known profile's service or no notifying button characteristic. */
    data object ServiceAbsent : PttDialEnd

    /** The subscribe (or the bond the puck was armed with) needs pairing: terminal, never retried in the background. */
    data class NeedsPairing(
        val status: Int,
    ) : PttDialEnd

    /** No Bluetooth adapter on this phone. */
    data object NoHardware : PttDialEnd

    /** The address (or its type) is one this phone cannot dial. */
    data object Unsupported : PttDialEnd
}

/** How one sighting scan ended. */
internal enum class PttSight {
    /** The puck advertised: the stack has its address in its table now. */
    HIT,

    /** The window ran out with nothing heard. */
    MISSED,

    /** The scan did not run: refused (too frequent, or the stack's error), or no scanner while the adapter is off. */
    REFUSED,
}

/** The Android half: dials one puck through `BoardGatt`, scans for it, and reports the adapter. */
internal interface PttDialer {
    val adapterOn: StateFlow<Boolean>

    /** `STATE_ON` broadcasts heard: an edge counter, so a fast bounce that leaves [adapterOn] true still moves it. */
    val adapterOnEdges: StateFlow<Long>

    /** `BleConnectArbiter.busy`: some component (a mesh dial, a board, this link) holds the radio for a connect. */
    val connectBusy: StateFlow<Boolean>

    /** Whether the stack holds a bond with [address] now. */
    fun bonded(address: String): Boolean

    /**
     * Dials [device] per [request] and, once connected, runs the setup: discovery, the profile, the subscribe, the state
     * read, the battery read and the low-power ask. Every notify, the state read's value and the disconnect go into
     * [inbox] from the binder thread, in order; [onConnected] runs once the connect is up, before the setup.
     */
    suspend fun dial(
        device: PttDeviceRef,
        request: PttDialRequest,
        inbox: SendChannel<PttLinkItem>,
        onConnected: () -> Unit,
    ): PttDialEnd

    /**
     * One low-power scan filtered in the controller on [device]'s address, for at most [windowMs] on the elapsed clock,
     * ended at the first hit. The caller paces the starts ([PttLinkPolicy.SCAN_START_GAP_MS]).
     */
    suspend fun sight(
        device: PttDeviceRef,
        windowMs: Long,
    ): PttSight

    /** Follows the ACL edges of [address], the armed puck's, until told another or null. */
    fun watch(address: String?)

    /** A run of drops is over: lets the wake lock its first edge took go, and lets the next run take one. */
    fun dropRunOver()

    /** Closes every client this dialer has open or in flight, synchronously: the disarm and `onDestroy` path. */
    fun closeAll()
}
