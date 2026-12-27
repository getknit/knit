package app.getknit.knit.ptt

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import org.koin.core.Koin
import org.koin.core.context.GlobalContext

/** A button that is paired and never there: the link waits for it, and the presses come from the bridge. */
internal val ABSENT_BUTTON = PttDeviceRef(address = "02:00:00:00:00:71", addressType = null, profile = "hm10")

internal fun pttKoin(): Koin = GlobalContext.get()

/** What arming needs granted on this Android version, and its notification to be readable. */
internal fun pttPermissions(): Array<String> =
    buildList {
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

/** No tone, no recording: a device whose alarm volume was left at zero would refuse every press. */
internal fun letCuesBeHeard(context: Context) {
    val audio = context.getSystemService(AudioManager::class.java)
    if (audio.getStreamVolume(AudioManager.STREAM_ALARM) == 0) audio.setStreamVolume(AudioManager.STREAM_ALARM, 1, 0)
}

/** Whether Android lists [PttService] as started: an app may still ask that about its own services. */
@Suppress("DEPRECATION")
internal fun pttServiceRunning(context: Context): Boolean =
    context
        .getSystemService(ActivityManager::class.java)
        .getRunningServices(Int.MAX_VALUE)
        .any { it.service.className == PttService::class.java.name }
