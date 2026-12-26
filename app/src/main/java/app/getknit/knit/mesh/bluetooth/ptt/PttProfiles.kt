package app.getknit.knit.mesh.bluetooth.ptt

import java.util.Locale
import java.util.UUID

/** What one notify (or read) of a button's characteristic said, by its profile's table. */
internal sealed interface PttPress {
    data object Down : PttPress

    data object Up : PttPress

    /** A value the profile does not list: logged, never a press. [code] is its bytes in hex. */
    data class Other(
        val code: String,
    ) : PttPress
}

/**
 * One family of BLE push-to-talk button (GitHub #71): the service a puck of that family serves, the characteristic it
 * notifies its button on, and its table of exact values. [verified] says whether the table was pinned from a capture of
 * real hardware; an unverified profile decodes only what its family's public documentation lists.
 */
internal class PttProfile(
    val name: String,
    val service: UUID,
    val button: UUID,
    val verified: Boolean,
    private val table: (ByteArray) -> PttPress?,
) {
    /** [value] by this profile's table; anything the table does not list is [PttPress.Other], so nothing fails open. */
    fun decode(value: ByteArray): PttPress = table(value) ?: PttPress.Other(PttProfiles.hex(value))

    override fun toString(): String = name
}

/**
 * The button families the link knows, by name, and how a puck is matched to one (GitHub #71, the bluetooth design
 * pass's "exact-byte decode"). Each family has its own table of exact press and release values; a value outside it is
 * [PttPress.Other], logged and never treated as a press, so a firmware that sends something new, a garbled frame or a
 * look-alike service can end nothing worse than a hold. A family is added, or a table widened, only from a capture of
 * real hardware, with its bytes pinned in `PttProfilesTest`. Pure: no Android, JVM-tested.
 */
internal object PttProfiles {
    /** The Battery Service and its level, which a puck may serve beside its button. */
    val BATTERY_SERVICE: UUID = sig(0x180F)
    val BATTERY_LEVEL: UUID = sig(0x2A19)

    /** The standard Client Characteristic Configuration Descriptor. */
    val CCCD: UUID = sig(0x2902)

    /**
     * The HM-10 module family (BTECH BS-PTT "PTT-1", Pryme BT-PTT-Z, Focket PTT-Z01, PTT-U): `FFE0` / `FFE1`. Pinned
     * from the BS-PTT capture (2026-12-13, P9 and BlueZ): exactly `01 00` down and `00 00` up, and its read and the notify
     * that follows a subscribe give the current state the same way. The public PTT-Z01 captures report one byte, `01` /
     * `00`, which is listed too; nothing else is. `FFE0` is a generic serial service, which is why the table is exact.
     */
    val HM10 =
        PttProfile("hm10", sig(0xFFE0), sig(0xFFE1), verified = true) { v ->
            when {
                v.contentEquals(byteArrayOf(1, 0)) || v.contentEquals(byteArrayOf(1)) -> PttPress.Down
                v.contentEquals(byteArrayOf(0, 0)) || v.contentEquals(byteArrayOf(0)) -> PttPress.Up
                else -> null
            }
        }

    /**
     * Inrico BT02, Klein Blu-PTT, Twiins, TAM. **Unverified:** no capture; the table is the family's published one,
     * one byte, `01` down and `00` up. Its emergency key (`08`) and everything else is [PttPress.Other].
     */
    val INRICO =
        PttProfile(
            "inrico",
            UUID.fromString("89a8591d-bb19-485b-9f59-58492bc33e24"),
            UUID.fromString("894c8042-e841-461c-a5c9-5a73d25db08e"),
            verified = false,
        ) { v ->
            when {
                v.contentEquals(byteArrayOf(1)) -> PttPress.Down
                v.contentEquals(byteArrayOf(0)) -> PttPress.Up
                else -> null
            }
        }

    /**
     * AINA APTT V1/V2. **Unverified:** no capture, and the UUIDs' tails are from AINA's public protocol note, to check
     * against the first puck. One byte, a bitmask of documented keys: [AINA_PTT1] (`01`), emergency (`02`), PTT2 (`04`).
     * Only PTT1 is read: set is down, clear is up. A byte with any undocumented bit set, or a frame not one byte long,
     * is [PttPress.Other]. AINA's configuration bits (`0x20 | 0x10`) are not written: no hardware to verify them on.
     */
    val AINA =
        PttProfile(
            "aina",
            UUID.fromString("127face1-cb21-11e5-93d0-0002a5d5c51b"),
            UUID.fromString("127fbeef-cb21-11e5-93d0-0002a5d5c51b"),
            verified = false,
        ) { v ->
            val b = v.singleOrNull()?.toInt()?.and(BYTE)
            when {
                b == null || b and AINA_DOCUMENTED.inv() != 0 -> null
                b and AINA_PTT1 != 0 -> PttPress.Down
                else -> PttPress.Up
            }
        }

    /** Matched in this order when the puck's own choice is absent: the specific 128-bit services before generic `FFE0`. */
    val ALL: List<PttProfile> = listOf(INRICO, AINA, HM10)

    /**
     * Stored when the chooser could not tell the family (Android 13 returns only the address, or the advert named no
     * known service): no profile has this name, so [byName] is null, [forServices] picks by [ALL]'s order after
     * discovery, and the sighting scan looks for every family's service ([PttLinkPolicy.sightPlan]). Never `hm10` by
     * default: a guessed family would be preferred over the puck's real one when it serves both.
     */
    const val AUTO = "auto"

    /** The family whose service an advert lists, by [ALL]'s order, else [AUTO]. */
    fun forAdvert(services: Collection<UUID>): String = ALL.firstOrNull { it.service in services }?.name ?: AUTO

    /** The profile called [name], or null. */
    fun byName(name: String?): PttProfile? = ALL.firstOrNull { it.name == name }

    /**
     * The profile for a puck that served [found] after discovery: [preferred] (the profile chosen at association) when
     * its service is there, else the first of [ALL] whose service is, else null (a puck the link cannot follow).
     */
    fun forServices(
        found: Set<UUID>,
        preferred: String?,
    ): PttProfile? = byName(preferred)?.takeIf { it.service in found } ?: ALL.firstOrNull { it.service in found }

    /** A Battery Level read as percent, or null when it is not one byte in 0..100. */
    fun batteryPercent(value: ByteArray): Int? =
        value
            .singleOrNull()
            ?.toInt()
            ?.and(BYTE)
            ?.takeIf { it in 0..PERCENT }

    /** [value] in hex for a log line, at most [HEX_MAX] bytes, then how many more there were. */
    fun hex(value: ByteArray): String {
        if (value.isEmpty()) return "empty"
        val shown = value.take(HEX_MAX).joinToString(" ") { "%02x".format(Locale.ROOT, it.toInt() and BYTE) }
        return if (value.size > HEX_MAX) "$shown +${value.size - HEX_MAX}" else shown
    }

    private const val BYTE = 0xFF
    private const val PERCENT = 100
    private const val HEX_MAX = 8
    private const val AINA_PTT1 = 0x01
    private const val AINA_DOCUMENTED = 0x07

    private fun sig(short: Int): UUID = UUID.fromString("0000%04x-0000-1000-8000-00805f9b34fb".format(Locale.ROOT, short))
}
