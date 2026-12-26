package app.getknit.knit.mesh.bluetooth.ptt

import android.app.Activity
import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.location.ScanLocationGate
import app.getknit.knit.ptt.PttChooserStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * [PttCompanionChooser.open] on Android 11, where the search dies with the activity that asked (GitHub #71). Robolectric
 * shadows `CompanionDeviceManager.associate`, so the platform's `CallbackProxy` constructor, whose `(Activity)` cast threw
 * on an app context, never runs here: that cast is proved on an API 30 emulator, not by this test. What this proves is
 * Knit's own half: an activity already gone is answered Cancelled without asking, and one destroyed while the search runs
 * is answered Cancelled at once, not after the 25 s bound.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [30])
class PttCompanionChooserTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP, true)
        shadowOf(context.getSystemService(BluetoothManager::class.java).adapter).setEnabled(true)
    }

    private fun TestScope.chooser() =
        PttCompanionChooser(
            context,
            ScanLocationGate.NEVER_BLOCKED,
            clock = { testScheduler.currentTime },
            main = StandardTestDispatcher(testScheduler),
        )

    @Test
    fun aScreenDestroyedWhileTheSearchRunsIsCancelledAtOnce() =
        runTest {
            val screen = Robolectric.buildActivity(Activity::class.java).setup()
            val open = async { chooser().open(screen.get()) }
            runCurrent()
            assertFalse("asked, and waiting", open.isCompleted)
            advanceTimeBy(1_000L)
            screen.pause().stop().destroy()
            runCurrent()
            assertTrue(open.isCompleted)
            assertEquals(PttChooserStart.Cancelled, open.await())
            assertTrue("not the bound's silence", testScheduler.currentTime < PttChoicePolicy.OPEN_BOUND_MS)
        }

    @Test
    fun aScreenAlreadyGoneIsCancelledWithoutAsking() =
        runTest {
            val screen = Robolectric.buildActivity(Activity::class.java).setup()
            screen.pause().stop().destroy()
            assertEquals(PttChooserStart.Cancelled, chooser().open(screen.get()))
        }

    @Test
    fun aSearchNobodyAnswersRunsOutAtTheBound() =
        runTest {
            val screen = Robolectric.buildActivity(Activity::class.java).setup()
            val before = lifecycleWatchers()
            val open = async { chooser().open(screen.get()) }
            runCurrent()
            assertEquals("the screen is watched while Android looks", before + 1, lifecycleWatchers())
            advanceTimeBy(PttChoicePolicy.OPEN_BOUND_MS + 2_000L)
            runCurrent()
            assertEquals(PttChooserStart.NothingFound, open.await())
            assertEquals("and nothing holds it afterwards", before, lifecycleWatchers())
        }

    private fun lifecycleWatchers(): Int =
        ReflectionHelpers.getField<List<*>>(ApplicationProvider.getApplicationContext<Application>(), "mActivityLifecycleCallbacks").size

    @Test
    fun locationOffIsSaidBeforeAsking() =
        runTest {
            val screen = Robolectric.buildActivity(Activity::class.java).setup()
            val off =
                object : ScanLocationGate by ScanLocationGate.NEVER_BLOCKED {
                    override fun locationOn() = false
                }
            val chooser = PttCompanionChooser(context, off, { testScheduler.currentTime }, StandardTestDispatcher(testScheduler))
            assertEquals(PttChooserStart.LocationOff, chooser.open(screen.get()))
        }
}
