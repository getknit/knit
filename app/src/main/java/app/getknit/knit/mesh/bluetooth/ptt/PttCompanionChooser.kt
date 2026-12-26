package app.getknit.knit.mesh.bluetooth.ptt

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.Parcelable
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import app.getknit.knit.location.ScanLocationGate
import app.getknit.knit.mesh.power.ElapsedWait
import app.getknit.knit.ptt.PttButtonChooser
import app.getknit.knit.ptt.PttChooserStart
import app.getknit.knit.ptt.PttChosen
import app.getknit.knit.ptt.PttDeviceRef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.regex.Pattern
import kotlin.coroutines.CoroutineContext

private const val TAG = "PttButton"

/**
 * Choosing the push-to-talk button in Android's own device list, `CompanionDeviceManager.associate` (GitHub #71, ADR
 * 2026-12.9f2t): the system scans and draws the list, so Knit asks for no permission and sees only the device the user
 * picks. The decisions are [PttChoicePolicy]'s; this class is the platform half.
 *
 * - **No background presence.** No `CompanionDeviceService`, no `startObservingDevicePresence`, no companion permission.
 *   An association is not only a record: Android exempts an app that holds one from the limits on starting activities
 *   from the background, which the peer update's relaunch and install confirmation then get too (accepted in the ADR).
 *   The stored button, never the record, decides what Knit listens to.
 * - **Asked from the screen's activity** ([open]'s `from`): Android 10 to 12 cast the manager's context to `Activity`
 *   and tie the search to its lifecycle, so the app context's manager threw `ClassCastException` there, and a rotation
 *   ends the search unanswered ([PttChooserStart.Cancelled]). The app context's manager serves [release] only.
 * - **[release] assumes Knit makes no other association.** It gives back every record but the kept button's newest, so
 *   a second use of `CompanionDeviceManager` (none on 2026-12-26) must narrow it first.
 * - **[open] is bounded on the elapsed clock** ([PttChoicePolicy.OPEN_BOUND_MS]): Android 10 and 11 hand the list over
 *   only on the first device found and say nothing when their scan runs out. Each call waits on its own answer, so a
 *   list cancelled after it opened, whose `onFailure` comes later, leaves the next call alone.
 * - **[chosen] reads `EXTRA_DEVICE` first on every level** (Android 14 still sets it beside `EXTRA_ASSOCIATION`, a
 *   `ScanResult` for an LE filter): the address, the advertised services, and the address type on API 35. Then the
 *   association's device (API 34), then its address (API 33).
 * - `associate` throws `IllegalStateException` without the `companion_device_setup` uses-feature (`src/ptt`'s manifest),
 *   and `disassociate` throws `IllegalArgumentException` for a record already gone: both are caught.
 */
@SuppressLint("MissingPermission")
internal class PttCompanionChooser(
    context: Context,
    private val location: ScanLocationGate,
    clock: () -> Long = SystemClock::elapsedRealtime,
    private val main: CoroutineContext = Dispatchers.Main.immediate,
) : PttButtonChooser {
    private val app = context.applicationContext
    private val manager: CompanionDeviceManager? = app.getSystemService(CompanionDeviceManager::class.java)
    private val bluetooth: BluetoothManager? = app.getSystemService(BluetoothManager::class.java)
    private val elapsedWait = ElapsedWait(clock)
    private val opening = Mutex()

    override val supported: Boolean =
        manager != null && app.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)

    override suspend fun open(from: Activity): PttChooserStart =
        opening.withLock {
            val answer = CompletableDeferred<PttChooserStart>()
            // Set on the main thread, closed on every way out: a cancel that lands as withContext returns still closes it.
            var watch: AutoCloseable? = null
            try {
                val early = withContext(main) { ask(from, answer) { watch = it } }
                if (early != null) return@withLock early
                val start = elapsedWait.runWithin(PttChoicePolicy.OPEN_BOUND_MS) { answer.await() } ?: PttChooserStart.NothingFound
                Log.i(TAG, "ptt chooser open: ${start.javaClass.simpleName}")
                start
            } finally {
                watch?.close()
            }
        }

    // On the main thread, so the activity cannot be destroyed between the check and the watch. Null once asked.
    private fun ask(
        from: Activity,
        answer: CompletableDeferred<PttChooserStart>,
        watching: (AutoCloseable) -> Unit,
    ): PttChooserStart? {
        val refused =
            PttChoicePolicy.refusal(
                screenGone = from.isFinishing || from.isDestroyed,
                supported = supported,
                adapterOn = bluetooth?.adapter?.isEnabled,
                locationOn = location.locationOn(),
            )
        if (refused != null) {
            Log.i(TAG, "ptt chooser refused: ${refused.javaClass.simpleName}")
            return refused
        }
        // The asking activity's own manager: Android 10 to 12 cast its context to Activity (an app context threw
        // ClassCastException there). Android 13 and later don't care, so one path serves every level.
        val cdm = from.getSystemService(CompanionDeviceManager::class.java) ?: return PttChooserStart.Failed
        if (PttChoicePolicy.searchEndsWithScreen(Build.VERSION.SDK_INT)) watching(endsWith(from, answer))
        val callback =
            object : CompanionDeviceManager.Callback() {
                // API 33's onAssociationPending forwards here by default, so this one override serves every level.
                @Deprecated("Deprecated in Java")
                override fun onDeviceFound(intentSender: IntentSender) {
                    answer.complete(PttChooserStart.Ready(intentSender))
                }

                override fun onFailure(error: CharSequence?) {
                    // Also called after a list that opened was closed: that answer is taken, and this is dropped.
                    if (answer.complete(PttChooserStart.Failed)) Log.i(TAG, "ptt chooser failed: $error")
                }
            }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                cdm.associate(request(), ContextCompat.getMainExecutor(app), callback)
            } else {
                @Suppress("DEPRECATION")
                cdm.associate(request(), callback, Handler(Looper.getMainLooper()))
            }
            null
        } catch (
            @Suppress("TooGenericExceptionCaught") e: RuntimeException, // the uses-feature missing, a dead service
        ) {
            Log.i(TAG, "ptt chooser threw ${e.javaClass.simpleName}")
            PttChooserStart.Failed
        }
    }

    // Android 10 to 12 end the search unanswered when [from] is destroyed: answer Cancelled then, not the bound's silence.
    // The handle unregisters, so nothing here holds the activity once open() has returned.
    private fun endsWith(
        from: Activity,
        answer: CompletableDeferred<PttChooserStart>,
    ): AutoCloseable {
        val application = from.application
        val callbacks =
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityDestroyed(activity: Activity) {
                    if (activity === from && answer.complete(PttChooserStart.Cancelled)) {
                        Log.i(TAG, "ptt chooser: the asking screen went away")
                    }
                }

                override fun onActivityCreated(
                    activity: Activity,
                    savedInstanceState: Bundle?,
                ) = Unit

                override fun onActivityStarted(activity: Activity) = Unit

                override fun onActivityResumed(activity: Activity) = Unit

                override fun onActivityPaused(activity: Activity) = Unit

                override fun onActivityStopped(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(
                    activity: Activity,
                    outState: Bundle,
                ) = Unit
            }
        application.registerActivityLifecycleCallbacks(callbacks)
        return AutoCloseable { application.unregisterActivityLifecycleCallbacks(callbacks) }
    }

    override fun chosen(
        resultCode: Int,
        data: Intent?,
    ): PttChosen {
        if (resultCode != PttChoicePolicy.RESULT_OK) {
            return PttChoicePolicy.notChosen(resultCode).also { Log.i(TAG, "ptt chooser result $resultCode: ${it.javaClass.simpleName}") }
        }
        val picked = data?.let(::fromDevice) ?: data?.let(::fromAssociation)
        val device = picked?.let { (via, ref) -> ref?.also { log(via, it) } }
        if (device == null) Log.i(TAG, "ptt chooser result names no dialable device")
        return device?.let { PttChosen.Button(it) } ?: PttChosen.Failed
    }

    override suspend fun release(keep: PttDeviceRef?) {
        val cdm = manager ?: return
        if (!supported) return
        withContext(Dispatchers.IO) {
            try {
                val stale = PttChoicePolicy.stale(records(cdm), keep?.address)
                val released = stale.count { giveBack(cdm, it) }
                if (stale.isNotEmpty()) Log.i(TAG, "ptt chooser released $released/${stale.size}")
            } catch (
                @Suppress("TooGenericExceptionCaught") e: RuntimeException, // never throws: the record is only a leftover
            ) {
                Log.i(TAG, "ptt chooser release failed: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun request(): AssociationRequest =
        AssociationRequest
            .Builder()
            .apply {
                for (f in PttChoicePolicy.FILTERS) {
                    val filter = BluetoothLeDeviceFilter.Builder()
                    f.service?.let { filter.setScanFilter(ScanFilter.Builder().setServiceUuid(ParcelUuid(it)).build()) }
                    f.namePattern?.let { filter.setNamePattern(Pattern.compile(it)) }
                    addDeviceFilter(filter.build())
                }
            }.build()

    // EXTRA_DEVICE: a ScanResult for an LE filter (the only kind asked for), a BluetoothDevice for a classic one.
    // Deprecated for AssociationInfo.associatedDevice, which is API 34 and null below; Android 14 still sets it.
    @Suppress("DEPRECATION")
    private fun fromDevice(data: Intent): Pair<String, PttDeviceRef?>? =
        when (val found = IntentCompat.getParcelableExtra(data, CompanionDeviceManager.EXTRA_DEVICE, Parcelable::class.java)) {
            is ScanResult -> "device" to ref(found)
            is BluetoothDevice -> "device" to ref(found, null)
            else -> null
        }

    private fun fromAssociation(data: Intent): Pair<String, PttDeviceRef?>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val info =
            IntentCompat.getParcelableExtra(data, CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo::class.java)
                ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val associated = info.associatedDevice
            associated?.bleDevice?.let { return "association" to ref(it) }
            associated?.bluetoothDevice?.let { return "association" to ref(it, null) }
        }
        return "association" to PttChoicePolicy.chosen(info.deviceMacAddress?.toString(), null, null, Build.VERSION.SDK_INT)
    }

    private fun ref(result: ScanResult): PttDeviceRef? =
        ref(
            result.device ?: return null,
            result.scanRecord
                ?.serviceUuids
                ?.map { it.uuid }
                .orEmpty(),
        )

    private fun ref(
        device: BluetoothDevice,
        services: List<UUID>?,
    ): PttDeviceRef? {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) device.addressType else null
        return PttChoicePolicy.chosen(device.address, type, services, Build.VERSION.SDK_INT)
    }

    private fun log(
        via: String,
        device: PttDeviceRef,
    ) {
        Log.i(
            TAG,
            "ptt chooser chose ${PttLinkPolicy.tail(device.address)} type=${device.addressType} profile=${device.profile} via=$via",
        )
    }

    private fun records(cdm: CompanionDeviceManager): List<PttAssociation> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            cdm.myAssociations.mapNotNull { info -> info.deviceMacAddress?.let { PttAssociation(info.id, it.toString()) } }
        } else {
            @Suppress("DEPRECATION")
            cdm.associations.map { PttAssociation(null, it) }
        }

    // Before API 33 the record is named by its address exactly as Android stored it (case-sensitive), which `records` read.
    private fun giveBack(
        cdm: CompanionDeviceManager,
        record: PttAssociation,
    ): Boolean =
        try {
            val id = record.id
            if (id != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                cdm.disassociate(id)
            } else {
                @Suppress("DEPRECATION")
                cdm.disassociate(record.mac)
            }
            true
        } catch (
            @Suppress("TooGenericExceptionCaught") e: RuntimeException, // a record already gone: IllegalArgumentException
        ) {
            Log.i(TAG, "ptt chooser release of ${PttLinkPolicy.tail(record.mac)} failed: ${e.javaClass.simpleName}")
            false
        }
}
