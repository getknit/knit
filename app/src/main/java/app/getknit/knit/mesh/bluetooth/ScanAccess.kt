package app.getknit.knit.mesh.bluetooth

import app.getknit.knit.location.ScanLocationGate
import app.getknit.knit.mesh.power.PowerPolicy

/**
 * Why a Bluetooth scan on Android 10 or 11 registers and hears nothing (GitHub #72). `GattService` asks
 * `Utils.checkCallerHasFineLocation` once, at `startScan` (android-11.0.0_r1 `GattService.java:2055`), and filters every
 * result on that answer for the scan's life (`:1183`, which also re-checks the switch per result); no exception and no
 * `onScanFailed` say so.
 * - [LOCATION_OFF]: the phone's Location switch is off. API 29 and 30, on screen too.
 * - [OFF_SCREEN]: the fine-location app-op refuses this uid now. On API 30 a mesh service started off screen (a reboot, an
 *   update) holds no while-in-use exemption until Knit is opened once (ADR 2026-09.535d); read from the op's answer, never
 *   from the API level, since API 29's location-typed service passes it however it was started.
 */
enum class ScanBlock { LOCATION_OFF, OFF_SCREEN }

/**
 * The decisions a blocked scan changes (GitHub #72, ADR 2026-12.d33r). Pure, so the table is a JVM test. The scan is
 * still started while blocked: withholding it on our own reading of an OEM's rule would cost a phone whose stack answers
 * otherwise its discovery, and a started scan costs what it cost before #72.
 */
internal object ScanAccessPolicy {
    /** The last API level whose Bluetooth scan is gated on location; from 31 a scan needs `BLUETOOTH_SCAN` alone. */
    const val LAST_GATED_SDK = 30

    /** The gap after the first blocked window of a bring-up, on the elapsed clock: one prompt re-read (A4). */
    const val REREAD_GAP_MS = PowerPolicy.HUNT_IDLE_MS

    fun gated(sdkInt: Int): Boolean = sdkInt <= LAST_GATED_SDK

    /** What blocks a scan started now, null when nothing does: the switch first, since the op cannot help with it off. */
    fun block(
        sdkInt: Int,
        locationOn: Boolean,
        fineLocationAllowed: Boolean,
    ): ScanBlock? =
        when {
            !gated(sdkInt) -> null
            !locationOn -> ScanBlock.LOCATION_OFF
            !fineLocationAllowed -> ScanBlock.OFF_SCREEN
            else -> null
        }

    /**
     * A window's block from the read at its start and the read at its end (A3). The stack fixes the app-op at `startScan`
     * and re-checks only the switch on every result, so the start read blocks the window whatever it found, while the end
     * read blocks it only for the switch: an op refused after the start leaves that scan hearing. The switch wins, as in
     * [block]. (The end read still publishes what it found; it is the next window's verdict.)
     */
    fun windowBlock(
        atStart: ScanBlock?,
        atEnd: ScanBlock?,
    ): ScanBlock? = if (atEnd == ScanBlock.LOCATION_OFF) ScanBlock.LOCATION_OFF else atStart

    /** A blocked window never runs Coded alone (A4): it hears nothing on any PHY, and a Coded-only one spends a start too. */
    fun phys(
        planned: ScanPhys,
        blocked: Boolean,
    ): ScanPhys = if (blocked && planned == ScanPhys.CODED) ScanPhys.ALL else planned

    /**
     * The gap after a window that [block] blocked, null for one that ran unblocked: the first blocked window of a bring-up
     * ([rereadOwed]) gets one short re-read, since a sticky restart can scan before the service's foreground-location
     * capability lands and no event ends that; every other blocked gap is the settled floor, since the events that end a
     * block (the switch's broadcast, a heal, Knit coming on screen) wake the scan themselves.
     */
    fun gap(
        block: ScanBlock?,
        rereadOwed: Boolean,
    ): ScanPlan.BlockedGap? =
        when {
            block == null -> null
            rereadOwed -> ScanPlan.BlockedGap.REREAD
            else -> ScanPlan.BlockedGap.FLOOR
        }

    /** What a presence window's end makes of it: [clean] for `seesNewcomers`, an Aware miss, and the GATT quiet rule. */
    data class Verdict(
        /** The scan ran its length registered and unblocked: the plane watched for newcomers through it. */
        val clean: Boolean,
        /** Every Aware candidate it did not hear missed a window ([AwareCandidateTracker.onWindow]). */
        val countsAsMiss: Boolean,
        /** It counts as GATT-payload quiet time (rule 3): a blocked window heard nobody, so nobody was quiet in it. */
        val quietTime: Boolean,
        /** Why a window that is not [clean] is not, for the `bt newcomers unwatched` line. */
        val why: String,
    )

    fun verdict(
        ranClean: Boolean,
        block: ScanBlock?,
        full: Boolean,
        phys: ScanPhys,
    ): Verdict {
        val clean = ranClean && block == null
        return Verdict(
            clean = clean,
            countsAsMiss = clean && full && phys != ScanPhys.CODED,
            quietTime = block == null && phys != ScanPhys.CODED,
            why = block?.let(::blockedWhy) ?: NewcomerWatch.NOT_REGISTERED,
        )
    }

    /** The reason a blocked scan gives on the `bt newcomers unwatched` line. */
    fun blockedWhy(block: ScanBlock): String = "scan blocked $block"
}

/**
 * The scan's block as this plane last read it (GitHub #72): read on API 29-30 only, through [gate], and published to
 * [onChange] on each change, under one lock so the health and the log lines follow the order the reads were taken in.
 * On API 31 and later [read] answers null and [watch] subscribes nothing, without calling [gate] at all.
 *
 * - **A stale read never publishes** (A2): each [read] takes a ticket before it asks the stack, and publishes only if no
 *   other read began and no off edge ([clear], [close]) came while it asked. It still answers its own reading, which is
 *   what the window it was taken for judges.
 * - **An off edge** clears the block at once: [clear] for the adapter going off, [close] for `stop()`, after which no
 *   read publishes until the next [open]. A read begun before either never publishes, even after a later [open]; one
 *   begun after an adapter off publishes (it is a fresh reading, and the health reads the radio off first).
 * - **No caller holds a lock across a read**, and [read] holds [lock] only around its ticket and its publish, never across
 *   the gate's binder calls: the transport calls it from coroutines launched off main-thread callbacks, without the start
 *   fence, so the A2 guard is all here.
 * - **A failed read** answers not blocked, for that half: a phone whose stack we cannot read scans as it did before #72.
 *
 * Pure (the gate is an interface); JVM-tested ([app.getknit.knit.mesh.bluetooth.ScanAccessTest]).
 */
internal class ScanAccess(
    private val sdkInt: Int,
    private val gate: ScanLocationGate,
    /** Called under the lock on each change, with what read or edge made it. */
    private val onChange: (block: ScanBlock?, why: String) -> Unit,
) {
    /** Whether this phone's scan is gated on location at all; false from API 31. */
    val gated: Boolean = ScanAccessPolicy.gated(sdkInt)

    // `internal` so the test can pin that [onChange] runs while it is held.
    internal val lock = Any()
    private var ticket = 0L
    private var open = false
    private var sessionId = 0L

    /** The block last published: null while nothing blocks, on API 31+, and after an off edge. */
    @Volatile
    var current: ScanBlock? = null
        private set

    /** A session began (`raise`): reads publish from now. */
    fun open() {
        synchronized(lock) {
            open = true
            sessionId++
            ticket++
        }
    }

    /** The session ended (`stop()`, [why]): the block is forgotten, and no read publishes until the next [open]. */
    fun close(why: String) {
        synchronized(lock) {
            open = false
            sessionId++
            ticket++
            set(null, why)
        }
    }

    /**
     * The session a late read belongs to, taken where it is launched (a main-thread callback): [read] with it publishes
     * nothing once a stop() or a later start() moved it, however late the launched read runs. Null while stopped.
     */
    fun session(): Long? = synchronized(lock) { if (open) sessionId else null }

    /** The adapter went off ([why]): the block is forgotten now, and a read begun before this never publishes. */
    fun clear(why: String) {
        synchronized(lock) {
            ticket++
            set(null, why)
        }
    }

    /**
     * Reads the block now, for [why], and publishes it unless it went stale while it asked, or it was launched for a
     * [session] that has ended. Answers its own reading either way. Two binder calls at most (one with the switch off),
     * so never on the main thread.
     */
    fun read(
        why: String,
        session: Long? = null,
    ): ScanBlock? {
        if (!gated) return null
        val mine =
            synchronized(lock) {
                if (session != null && session != sessionId) return null
                ++ticket
            }
        val on = runCatching { gate.locationOn() }.getOrDefault(true)
        // The op cannot unblock a phone whose switch is off, so it is not asked then.
        val allowed = !on || runCatching { gate.fineLocationAllowed() }.getOrDefault(true)
        val block = ScanAccessPolicy.block(sdkInt, on, allowed)
        synchronized(lock) { if (open && mine == ticket) set(block, why) }
        return block
    }

    /** Subscribes [onSwitch] to the Location switch on a gated phone; null on API 31+ (the gate is never asked) or failure. */
    fun watch(onSwitch: () -> Unit): AutoCloseable? = if (gated) gate.watchSwitch(onSwitch) else null

    // Callers hold [lock].
    private fun set(
        block: ScanBlock?,
        why: String,
    ) {
        if (current == block) return
        current = block
        onChange(block, why)
    }
}
