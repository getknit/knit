package app.getknit.knit.ptt

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import app.getknit.knit.di.PTT_WIRED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Arming without what the armed service needs starts nothing. A service started without the microphone or Bluetooth cannot
 * claim its foreground state, and Android ends the process for that, so [PttService.arm] has to refuse before it starts one.
 *
 * Every test begins with nothing granted (the orchestrator clears the app's data first, grants included), which is checked
 * and never assumed. It is a class of its own because [PttServiceInstrumentedTest] is granted everything, and taking a
 * permission back ends the process.
 */
@RunWith(AndroidJUnit4::class)
class PttArmPermissionInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Before
    fun nothingGranted() {
        check(PTT_WIRED) { "The androidTest APK must be built with the PTT button (-PpttButton=true, debug's default)." }
        check(!granted(Manifest.permission.RECORD_AUDIO)) { "The microphone is granted already: run this under the orchestrator." }
    }

    @Test
    fun armingWithoutTheMicrophoneIsRefusedAndStartsNothing() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.BLUETOOTH_CONNECT)
        }
        assertEquals(PttArmStart.REFUSED, PttService.arm(context))
        assertFalse("a service was started", pttServiceRunning(context))
    }

    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.S) // no Nearby devices permission to be without before Android 12
    fun armingWithoutBluetoothSaysSoAndStartsNothing() {
        check(!granted(Manifest.permission.BLUETOOTH_CONNECT)) { "Bluetooth is granted already: run this under the orchestrator." }
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        assertEquals(PttArmStart.NO_BLUETOOTH, PttService.arm(context))
        assertFalse("a service was started", pttServiceRunning(context))
    }

    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
