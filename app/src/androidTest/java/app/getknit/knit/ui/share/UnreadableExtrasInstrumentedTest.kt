package app.getknit.knit.ui.share

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Parcel
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.getknit.knit.MainActivity
import app.getknit.knit.ui.BackgroundStarts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #379: another app starts [MainActivity] with an extra of a class Knit does not have. Knit opens as for a plain
 * launch, its process (the mesh's) stays up, and the extras are gone before anything else can read them. Before the
 * fix the read in `handleShareIntent` threw out of `onCreate` or `onNewIntent` and took the process down, this test's
 * with it.
 *
 * The bundle is a real one that will not read: a `Rect` whose class name is changed in the marshalled bytes. A launch
 * reaches Knit through `system_server` still parcelled, as a hostile app's would; a share into the running activity is
 * handed to `onNewIntent` directly, as singleTask's re-delivery does. Before the fix (2026-12-04) every test but the
 * fixture's failed on an API 29 emulator, at the stream's read, the route's read and `onNewIntent`'s stream read. On
 * API 36 the value Knit never reads did not throw, since lazy bundles leave it unread, and the other two failed. Needs
 * no seed.
 */
@RunWith(AndroidJUnit4::class)
class UnreadableExtrasInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun allowStarts() = BackgroundStarts.allow()

    @Test
    fun theFixtureWillNotReadInThisProcess() {
        val intent = unreadable(Intent(Intent.ACTION_SEND), Intent.EXTRA_STREAM)

        // Read as Knit reads a share's stream. On API 33 and later a typed read of another type (`getStringExtra`)
        // answers null without deserializing the value, so the poison goes where Knit asks for a Parcelable.
        assertThrows(RuntimeException::class.java) { IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) }
    }

    @Test
    fun aShareWhoseStreamWillNotReadOpensKnitWithTheExtrasGone() {
        val intent = unreadable(Intent(Intent.ACTION_SEND).setType("image/png"), Intent.EXTRA_STREAM)

        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { assertNull(it.intent.extras) }
        }
    }

    @Test
    fun aLaunchCarryingAValueKnitNeverReadsOpensKnit() {
        val intent = unreadable(Intent(Intent.ACTION_MAIN), "com.example.UNUSED")

        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    // The route's read unparcelled every value and threw: dropped, so finish() cannot unparcel it again.
                    assertNull(it.intent.extras)
                } else {
                    // Lazy values: nobody read that key, so it never threw and the extras stay.
                    assertNotNull(it.intent.extras)
                }
            }
        }
    }

    @Test
    fun aShareIntoARunningKnitWhoseStreamWillNotReadLeavesItRunning() {
        // An empty share first: ActivityScenario follows the activity only while its intent `filterEquals` the one it
        // started, and onNewIntent's setIntent replaces it, so both are shares of one type to one component.
        val first = Intent(Intent.ACTION_SEND).setType("image/png").setClassName(context, MainActivity::class.java.name)
        ActivityScenario.launch<MainActivity>(first).use { scenario ->
            val share = unreadable(Intent(Intent.ACTION_SEND).setType("image/png"), Intent.EXTRA_STREAM)

            // What singleTask's re-delivery calls, with the bundle still parcelled as it arrives.
            scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, share) }

            scenario.onActivity {
                assertEquals(Intent.ACTION_SEND, it.intent.action)
                assertNull(it.intent.extras)
            }
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
        }
    }

    /**
     * [intent], aimed at [MainActivity], with a value under [key] that no process can read: a `Rect` written out, its
     * class name changed in the bytes to one that does not exist, read back still parcelled.
     */
    private fun unreadable(
        intent: Intent,
        key: String,
    ): Intent {
        intent.setClassName(context, MainActivity::class.java.name).putExtra(key, Rect(1, 2, 3, 4))
        val bytes =
            Parcel.obtain().run {
                try {
                    intent.writeToParcel(this, 0)
                    marshall()
                } finally {
                    recycle()
                }
            }
        val from = Rect::class.java.name.toByteArray(Charsets.UTF_16LE)
        val at = bytes.indexOf(from)
        check(at >= 0 && bytes.indexOf(from, at + 1) < 0) { "the class name is written once, as UTF-16" }
        "android.graphics.Recz".toByteArray(Charsets.UTF_16LE).copyInto(bytes, at)
        return Parcel.obtain().run {
            try {
                unmarshall(bytes, 0, bytes.size)
                setDataPosition(0)
                Intent.CREATOR.createFromParcel(this)
            } finally {
                recycle()
            }
        }
    }

    private fun ByteArray.indexOf(
        needle: ByteArray,
        from: Int = 0,
    ): Int = (from..size - needle.size).firstOrNull { at -> needle.indices.all { this[at + it] == needle[it] } } ?: -1
}
