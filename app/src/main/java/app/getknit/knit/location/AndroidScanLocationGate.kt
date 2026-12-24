package app.getknit.knit.location

import android.app.AppOpsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

/**
 * The platform half of [ScanLocationGate] (GitHub #72): the Location switch through `LocationManagerCompat`, and the
 * fine-location app-op through `AppOpsManager.checkOpNoThrow(String, int, String)`, which on API 29-30 evaluates the op
 * for the uid's state now (a `MODE_FOREGROUND` grant answers allowed only while the uid has the foreground-location
 * capability), as the stack's own `noteOp` does, but records nothing. On API 29-30 it is `unsafeCheckOpNoThrow` under its
 * older name (android-11.0.0_r1 `AppOpsManager.java:7172-7182`, both `checkOpNoThrow(strOpToOp(op), …)`); the SDK this
 * builds against deprecates the newer name instead. It never asks for a position, so it subscribes to no provider and
 * lights no location indicator; with [AndroidLocationSource] it is one of the two `android.location` importers detekt's
 * `ForbiddenImport` allows, and the only one that never reads a fix.
 *
 * A read that fails answers "not blocked": a phone whose stack we cannot read keeps the plane as it was before #72.
 *
 * The switch's broadcast, `LocationManager.MODE_CHANGED_ACTION`, is a protected broadcast sent by `system_server`'s
 * location service, so a `RECEIVER_NOT_EXPORTED` registration hears it, as the Bluetooth adapter's `ACTION_STATE_CHANGED`
 * is heard. The registration is guarded like the transport's: a ROM that throws degrades to the per-window read.
 */
class AndroidScanLocationGate(
    context: Context,
) : ScanLocationGate {
    private val app = context.applicationContext
    private val locations: LocationManager? = app.getSystemService(LocationManager::class.java)
    private val appOps: AppOpsManager? = app.getSystemService(AppOpsManager::class.java)

    override fun locationOn(): Boolean = locations?.let(LocationManagerCompat::isLocationEnabled) ?: true

    override fun fineLocationAllowed(): Boolean {
        val ops = appOps ?: return true
        return ops.checkOpNoThrow(AppOpsManager.OPSTR_FINE_LOCATION, Process.myUid(), app.packageName) ==
            AppOpsManager.MODE_ALLOWED
    }

    override fun watchSwitch(onChange: () -> Unit): AutoCloseable? {
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    onChange()
                }
            }
        val registered =
            runCatching {
                ContextCompat.registerReceiver(
                    app,
                    receiver,
                    IntentFilter(LocationManager.MODE_CHANGED_ACTION),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
            }.onFailure { Log.w(TAG, "location-mode receiver registration failed", it) }.isSuccess
        if (!registered) return null
        return AutoCloseable { val _ = runCatching { app.unregisterReceiver(receiver) } }
    }

    private companion object {
        const val TAG = "ScanLocationGate"
    }
}
