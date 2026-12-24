package app.getknit.knit.location

/**
 * The two things Android 10 and 11 check before a Bluetooth scan may hear anything (GitHub #72): the phone's Location
 * switch, and the fine-location app-op for this app's uid now. On API 29-30 `GattService.startScan` asks
 * `Utils.checkCallerHasFineLocation` once, when the scan starts: with either one refused, the scan registers, raises no
 * error and returns no result for as long as it runs. API 31 and later scan under `BLUETOOTH_SCAN` with
 * `neverForLocation`, and none of this applies there.
 *
 * Neither read touches a position: the switch is a setting and the app-op is a mode. The Bluetooth plane reads them
 * through `ScanAccess`, on API 29-30 only, so the one place this app reads where the user is stays
 * [AndroidLocationSource] (ADR 2026-09.tss4). [AndroidScanLocationGate] is the platform half; [NEVER_BLOCKED] is the
 * default, for a test or a build that wires none.
 */
interface ScanLocationGate {
    /** Whether the phone's Location switch is on. */
    fun locationOn(): Boolean

    /** Whether the fine-location app-op allows this app now, as the stack's check would find it (read, never noted). */
    fun fineLocationAllowed(): Boolean

    /**
     * Calls [onChange] on the main thread each time the Location switch moves, until the returned handle is closed. Null
     * when the subscription could not be made.
     */
    fun watchSwitch(onChange: () -> Unit): AutoCloseable?

    companion object {
        /** A gate that never blocks and watches nothing. */
        val NEVER_BLOCKED: ScanLocationGate =
            object : ScanLocationGate {
                override fun locationOn() = true

                override fun fineLocationAllowed() = true

                override fun watchSwitch(onChange: () -> Unit): AutoCloseable? = null
            }
    }
}
