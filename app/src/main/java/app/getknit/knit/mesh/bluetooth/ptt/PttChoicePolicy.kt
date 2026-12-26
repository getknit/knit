package app.getknit.knit.mesh.bluetooth.ptt

import app.getknit.knit.ptt.PttChooserStart
import app.getknit.knit.ptt.PttChosen
import app.getknit.knit.ptt.PttDeviceRef
import java.util.Locale
import java.util.UUID

/**
 * One filter of the system's device list: an advertised [service], a [namePattern] matched with `find()` against the
 * device's name, or both, which the platform ANDs (`BluetoothLeDeviceFilter.matches`).
 */
internal data class PttChooserFilter(
    val service: UUID?,
    val namePattern: String?,
)

/** One record `CompanionDeviceManager` keeps for Knit: its [id] (API 33+, null before) and the device's [mac]. */
internal data class PttAssociation(
    val id: Int?,
    val mac: String,
)

/**
 * What choosing a hardware push-to-talk button in Android's own list decides (GitHub #71, ADR 2026-12.9f2t): the
 * filters, whether to ask at all, what the list's result names, and which of Android's records to give back. Pure: no
 * Android, JVM-tested ([PttChoicePolicyTest]); [PttCompanionChooser] wires it.
 *
 * Read from AOSP (android10, 11 and 14 release branches): the list's filters are ORed; a name-only LE filter scans
 * unfiltered and matches `device.getName()` with `find()` in software; a bonded or connected device is listed only for
 * a single-device request with a classic filter that names its address, so a button is listed only while it is awake and
 * advertising.
 */
internal object PttChoicePolicy {
    /**
     * Any name containing "ptt", in any case: the BS-PTT's `PTT-1`, `BT-PTT-Z`, `PTT-Z01`, `Blu-PTT`. Of about 937
     * devices in the 2026-12 spike scans, 74 had names and only `PTT-1` matched.
     */
    const val NAME_PATTERN = "(?i)ptt"

    /**
     * Each family with a service of its own, and the name. `FFE0` alone is not a filter: it is the generic HM-10 serial
     * service, which a battery next door advertised as well, so the HM-10 pucks are found by name.
     */
    val FILTERS: List<PttChooserFilter> =
        PttProfiles.ALL.filter { it !== PttProfiles.HM10 }.map { PttChooserFilter(it.service, null) } +
            PttChooserFilter(null, NAME_PATTERN)

    /**
     * How long [PttCompanionChooser.open] waits for the list: the system's 20 s scan and a margin, since the scan starts
     * only once the system has bound its companion service (Android 11 fetches a profile description first). Android 10
     * and 11 hand the list over only on the first device found, and say nothing when their scan runs out.
     */
    const val OPEN_BOUND_MS = 25_000L

    /**
     * Whether the search dies with the screen that asked. Android 10 to 12 tie it to that activity
     * (`CompanionDeviceManager.CallbackProxy` registers for its lifecycle, and its `onActivityDestroyed` stops the scan
     * and drops the callback, so nothing is answered after a rotation); Android 13 removed that.
     */
    fun searchEndsWithScreen(sdkInt: Int): Boolean = sdkInt < API_TIRAMISU

    /**
     * Why not to ask for the list, or null to ask. [screenGone]: the activity that would ask is finishing or destroyed,
     * which on Android 10 to 12 would end the search unanswered. [adapterOn] is null on a phone with no Bluetooth adapter.
     */
    fun refusal(
        screenGone: Boolean,
        supported: Boolean,
        adapterOn: Boolean?,
        locationOn: Boolean,
    ): PttChooserStart? =
        when {
            screenGone -> PttChooserStart.Cancelled
            !supported || adapterOn == null -> PttChooserStart.Failed
            !adapterOn -> PttChooserStart.BluetoothOff
            !locationOn -> PttChooserStart.LocationOff
            else -> null
        }

    /**
     * What a result code that is not OK means. Android 14: `RESULT_CANCELED` (0) and `RESULT_USER_REJECTED` (1) are the
     * user's; `RESULT_DISCOVERY_TIMEOUT` (2) is the 20 s run out on an empty list; anything else is an error.
     */
    fun notChosen(resultCode: Int): PttChosen =
        when (resultCode) {
            RESULT_CANCELED, RESULT_USER_REJECTED -> PttChosen.Cancelled
            RESULT_DISCOVERY_TIMEOUT -> PttChosen.NothingFound
            else -> PttChosen.Failed
        }

    /**
     * The button the list returned: [address] upper-cased (`MacAddress` prints lower case, and the stack refuses it), its
     * [addressType] only when [sdkInt] can read one (API 35) and it is public or random, and the family its advert's
     * [services] name ([PttProfiles.AUTO] when they are unknown or name none). Null for an address no stack could dial.
     */
    fun chosen(
        address: String?,
        addressType: Int?,
        services: Collection<UUID>?,
        sdkInt: Int,
    ): PttDeviceRef? {
        val upper = address?.trim()?.uppercase(Locale.ROOT) ?: return null
        if (!MAC.matches(upper)) return null
        val type =
            addressType?.takeIf {
                sdkInt >= API_VANILLA_ICE_CREAM &&
                    (it == PttLinkPolicy.ADDRESS_TYPE_PUBLIC || it == PttLinkPolicy.ADDRESS_TYPE_RANDOM)
            }
        return PttDeviceRef(upper, type, services?.let(PttProfiles::forAdvert) ?: PttProfiles.AUTO)
    }

    /**
     * Which of Android's records to give back once [keep] (an address, or null for none) is stored: every other device's,
     * and every record of [keep] but the newest, since choosing the same device again makes a second record with a new
     * id. A record without an id (before API 33, one per address) for [keep] is kept.
     */
    fun stale(
        records: List<PttAssociation>,
        keep: String?,
    ): List<PttAssociation> {
        val mine = records.filter { keep != null && it.mac.equals(keep, ignoreCase = true) }
        val newest = mine.mapNotNull { it.id }.maxOrNull()
        return records.filter { it !in mine } + mine.filter { it.id != null && it.id != newest }
    }

    // `CompanionDeviceManager.RESULT_*` (the constants are API 33), here so the policy stays Android-free.
    const val RESULT_OK = -1
    const val RESULT_CANCELED = 0
    const val RESULT_USER_REJECTED = 1
    const val RESULT_DISCOVERY_TIMEOUT = 2

    private const val API_TIRAMISU = 33
    private const val API_VANILLA_ICE_CREAM = 35
    private val MAC = Regex("[0-9A-F]{2}(:[0-9A-F]{2}){5}")
}
