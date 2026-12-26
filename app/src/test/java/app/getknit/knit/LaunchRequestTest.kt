package app.getknit.knit

import android.content.Intent
import android.net.Uri
import android.os.BadParcelableException
import android.os.Parcelable
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #379: every extra [MainActivity] uses is read once, by [LaunchRequest.read], and an intent whose extras will not
 * read is a plain launch with its extras gone. Run on API 32, where `IntentCompat` reads a stream through the untyped
 * call, and on 36, where it takes the typed one.
 *
 * Robolectric does not unparcel a bundle the way a phone does, so [Unreadable] throws from the intent's getters as a
 * phone's bundle would from its first read. The real unparcel is `UnreadableExtrasInstrumentedTest`'s.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [32, 36])
class LaunchRequestTest {
    @Test
    fun aShareIsReadWhole() {
        val intent =
            Intent(Intent.ACTION_SEND)
                .setType("image/png")
                .putExtra(Intent.EXTRA_TEXT, "hello")
                .putExtra(Intent.EXTRA_STREAM, Uri.parse("content://com.example.files/a.png"))

        assertEquals(
            LaunchRequest(
                action = Intent.ACTION_SEND,
                type = "image/png",
                text = "hello",
                stream = "content://com.example.files/a.png",
            ),
            LaunchRequest.read(intent, demoRoutes = false, demoScenes = false),
        )
    }

    @Test
    fun aNotificationTapsRouteIsRead() {
        val intent = Intent(Intent.ACTION_MAIN).putExtra(MainActivity.EXTRA_ROUTE, "chat/nearby")

        assertEquals("chat/nearby", LaunchRequest.read(intent, demoRoutes = false, demoScenes = false).route)
    }

    /** Any app can send a route (GitHub #71): a screen no notification leads to is refused. `RouteInboxTest` has the shapes. */
    @Test
    fun aRouteNoNotificationSendsIsRefused() {
        for (route in listOf("settings", "backup?restore=true", "pttTarget")) {
            val intent = Intent(Intent.ACTION_MAIN).putExtra(MainActivity.EXTRA_ROUTE, route)
            assertEquals(route, null, LaunchRequest.read(intent, demoRoutes = false, demoScenes = false).route)
        }
    }

    @Test
    fun aViewKeepsItsLinkAndReadsNoShareExtras() {
        // The share's keys are poisoned: a VIEW that read them would throw and come back plain.
        val intent =
            Unreadable(Intent.ACTION_VIEW, Intent.EXTRA_TEXT, Intent.EXTRA_STREAM)
                .setData(Uri.parse("https://getknit.app/c#card"))
                .putExtra(Intent.EXTRA_TEXT, "hello")

        val request = LaunchRequest.read(intent, demoRoutes = false, demoScenes = false)

        assertEquals(LaunchRequest(action = Intent.ACTION_VIEW, dataString = "https://getknit.app/c#card"), request)
        assertNotNull("a request that reads keeps its extras", intent.extras)
    }

    @Test
    fun extrasThatWillNotReadAreAPlainLaunchWithTheExtrasGone() {
        // Each key Knit reads, alone: on Android 10 to 12L any first read throws; on 13 and later, the key holding it.
        for (bad in listOf(MainActivity.EXTRA_ROUTE, Intent.EXTRA_TEXT, Intent.EXTRA_STREAM)) {
            val intent =
                Unreadable(Intent.ACTION_SEND, bad)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "hello")

            assertEquals(bad, LaunchRequest.PLAIN, LaunchRequest.read(intent, demoRoutes = false, demoScenes = false))
            assertNull(bad, intent.extras)
        }
    }

    @Test
    fun aSerializableThatWillNotReadIsAPlainLaunchToo() {
        // What `Parcel.readSerializable` throws for a class Knit lacks: a plain RuntimeException, not a parcel one.
        val intent =
            Unreadable(Intent.ACTION_SEND, Intent.EXTRA_TEXT, failure = RuntimeException("Parcelable encountered ClassNotFoundException"))
                .putExtra(Intent.EXTRA_TEXT, "hello")

        assertEquals(LaunchRequest.PLAIN, LaunchRequest.read(intent, demoRoutes = false, demoScenes = false))
        assertNull(intent.extras)
    }

    @Test
    fun aValueNestedPastTheStackIsAPlainLaunchToo() {
        // An `Object[]` in an `Object[]`, thousands deep: the read recurses once per level and the stack runs out.
        val intent =
            Unreadable(Intent.ACTION_MAIN, MainActivity.EXTRA_ROUTE, failure = StackOverflowError("stack size 8MB"))
                .putExtra(MainActivity.EXTRA_ROUTE, "chat/nearby")

        assertEquals(LaunchRequest.PLAIN, LaunchRequest.read(intent, demoRoutes = false, demoScenes = false))
        assertNull(intent.extras)
    }

    @Test
    fun theDebugExtrasAreReadOnlyWhereTheBuildHonoursThem() {
        val honoured = Intent().putExtra(LaunchRequest.EXTRA_DEMO_ROUTE, "chat/nearby").putExtra(LaunchRequest.EXTRA_DEMO_SCENE, "call-out")
        // Poisoned, as a release build's would be: never read there, so no throw and nothing dropped.
        val release =
            Unreadable(null, LaunchRequest.EXTRA_DEMO_ROUTE, LaunchRequest.EXTRA_DEMO_SCENE)
                .putExtra(MainActivity.EXTRA_ROUTE, "chat/nearby")

        assertEquals(
            LaunchRequest(demoRoute = "chat/nearby", demoScene = "call-out"),
            LaunchRequest.read(honoured, demoRoutes = true, demoScenes = true),
        )
        assertEquals(LaunchRequest(route = "chat/nearby"), LaunchRequest.read(release, demoRoutes = false, demoScenes = false))
        assertNotNull(release.extras)
    }

    @Test
    fun noIntentIsAPlainLaunch() {
        assertEquals(LaunchRequest.PLAIN, LaunchRequest.read(null, demoRoutes = true, demoScenes = true))
    }

    /** An intent whose values under [bad] throw on reading, as a bundle holding a class Knit lacks does. */
    private class Unreadable(
        action: String?,
        private vararg val bad: String,
        private val failure: Throwable = BadParcelableException("ClassNotFoundException when unmarshalling: com.example.Missing"),
    ) : Intent(action) {
        private fun check(name: String?) {
            if (name in bad) throw failure
        }

        override fun getStringExtra(name: String?): String? {
            check(name)
            return super.getStringExtra(name)
        }

        override fun getCharSequenceExtra(name: String?): CharSequence? {
            check(name)
            return super.getCharSequenceExtra(name)
        }

        @Deprecated("Deprecated in Java")
        override fun <T : Parcelable?> getParcelableExtra(name: String?): T? {
            check(name)
            @Suppress("DEPRECATION")
            return super.getParcelableExtra(name)
        }

        override fun <T : Any?> getParcelableExtra(
            name: String?,
            clazz: Class<T>,
        ): T? {
            check(name)
            return super.getParcelableExtra(name, clazz)
        }
    }
}
