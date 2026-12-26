package app.getknit.knit.ptt

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/*
 * The seam between a hardware push-to-talk button's link (mesh/bluetooth/ptt/, the Bluetooth plane) and what a press
 * does ([PttController]): GitHub #71. The link reports what the button said and whether it is there; it never decides
 * what a press means, and nothing here opens a microphone.
 */

/**
 * What the paired button reported, in the order it happened. [atMs] is `SystemClock.elapsedRealtime()` when the link
 * heard it, so a limiter or a cap that reads it keeps counting through CPU suspend.
 */
sealed interface PttButtonEvent {
    val atMs: Long

    /** The button went down. Also sent at subscribe when the button already reads pressed: the press that woke it. */
    data class Down(
        override val atMs: Long,
    ) : PttButtonEvent

    /** The button came up. */
    data class Up(
        override val atMs: Long,
    ) : PttButtonEvent

    /** The link is up and subscribed: the next press will be heard. */
    data class LinkUp(
        override val atMs: Long,
    ) : PttButtonEvent

    /** The link went down. A hold in progress has lost its release. */
    data class LinkLost(
        override val atMs: Long,
    ) : PttButtonEvent

    /** A value the button's profile does not list: logged by the link, never a press. [code] is its bytes in hex. */
    data class Other(
        override val atMs: Long,
        val code: String,
    ) : PttButtonEvent
}

/** Where the link to the paired button stands, for the settings screen and the armed notification. */
enum class PttLinkState {
    /** Not armed: no client registered. */
    IDLE,

    /** A direct dial is running (on arm, or on the button advertising). */
    DIALING,

    /** Registered with the controller, waiting for the button to wake and advertise. */
    WAITING,

    /**
     * The phone has no Bluetooth connection left for the button: the stack dropped its last one, until a slot is freed or
     * the button links.
     */
    NO_SLOT,

    /**
     * The stack dropped the button's last connection, and a slot was freed for it or is kept for it: that press is lost and
     * the button sleeps, so the next long press links it.
     */
    SLOT_FREED,

    /** Connected and subscribed. */
    CONNECTED,

    /** The button asked for pairing at subscribe: terminal until the user re-pairs it; no retry in the background. */
    NEEDS_PAIRING,

    /** The button can't be followed (no Bluetooth, an address this phone can't dial): terminal until re-armed. */
    FAILED,
}

/**
 * The button the user chose: its [address], the LE address type seen at association ([addressType],
 * `BluetoothDevice.ADDRESS_TYPE_*`, null when it was not known), and the [profile] the link decodes it with, by name.
 * The address is the user's private data: never logged or written to the field log.
 */
data class PttDeviceRef(
    val address: String,
    val addressType: Int?,
    val profile: String,
)

/**
 * The link to one paired button. [events] has one collector, which reads them in order; [arm] registers a client for
 * [PttDeviceRef] and dials it once, [disarm] closes every client and stops reporting. Calls from any thread.
 */
interface PttButtonLink {
    val events: Flow<PttButtonEvent>
    val state: StateFlow<PttLinkState>

    /** The button's battery level in percent, when it reports one. */
    val battery: StateFlow<Int?>

    fun arm(device: PttDeviceRef)

    fun disarm()

    /** The button was just seen advertising (the companion-device appear event): it may earn one direct dial. */
    fun advertising() = Unit
}
