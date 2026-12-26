package app.getknit.knit

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.core.content.IntentCompat

/**
 * What [MainActivity] takes from an intent, read in one place before anything else asks the intent for an extra
 * (#379).
 *
 * The activity is exported, as the launcher's and the share sheet's target, so any app can start it with any extras,
 * among them a `Parcelable` or `Serializable` of a class Knit does not have. Reading one throws
 * (`BadParcelableException`, or a `RuntimeException` for a `Serializable`), and an app's process does not defuse
 * bundles the way `system_server` does. On Android 10 to 12L the first read of any extra unparcels every value. On 13
 * and later only a read that deserializes that value does: the stream's `Uri`, say (a typed read of a string answers
 * null for a value of another type). Uncaught, the throw takes down the process the mesh runs in.
 *
 * So every extra the activity uses is read here, under one catch. A request that will not read is logged and taken as
 * a plain launch, and its extras are dropped from the intent itself. Later readers are outside any catch: the
 * framework's own `Activity.finish()` asks the intent for autofill's restore token, which on 10 to 12L unparcels the
 * bundle again, and Navigation reads the activity's intent when KnitApp sets its graph. A request that reads keeps its
 * extras. On 10 to 12L every value is unparcelled by then. On 13 and later a value under a key nobody reads stays
 * unread: a key check does not deserialize it, and Navigation reads its own keys only from Knit's own intents.
 *
 * Only the keys Knit uses are read. Forcing every value to deserialize, to check the bundle, would bring back on 13
 * and later the Java deserialization of an arbitrary `Serializable` that lazy bundles avoid.
 */
internal data class LaunchRequest(
    val action: String? = null,
    val dataString: String? = null,
    val type: String? = null,
    /** A share's `EXTRA_TEXT`. */
    val text: String? = null,
    /** A share's `EXTRA_STREAM`, as the sender wrote it: nothing here reads it, and the chat checks it first (#284). */
    val stream: String? = null,
    /** A notification tap's deep-link route ([MainActivity.EXTRA_ROUTE], e.g. "chat/<id>"). */
    val route: String? = null,
    /** Debug and demo builds: the screen a launch asks for (`--es demo_route chat/nearby`). */
    val demoRoute: String? = null,
    /** The trailer director's build: the scene a launch asks for (`--es demo_scene call-out`). */
    val demoScene: String? = null,
) {
    companion object {
        private const val TAG = "LaunchRequest"
        const val EXTRA_DEMO_ROUTE = "demo_route"
        const val EXTRA_DEMO_SCENE = "demo_scene"

        // Any app can send this activity a route. The push-to-talk button's screens (`ptt`, `pttTarget`) arm a microphone and
        // choose who hears it, and no notification leads there: they open from Knit alone.
        // Compared in any case, as navigation matches a route.
        private const val PTT_ROUTES = "ptt"

        /** No intent, or one whose extras would not read. */
        val PLAIN = LaunchRequest()

        /**
         * [intent]'s request. [demoRoutes] and [demoScenes] say whether this build honours the debug extras; a release
         * build never reads them.
         */
        fun read(
            intent: Intent?,
            demoRoutes: Boolean = BuildConfig.SEED_DEMO || BuildConfig.DEBUG,
            demoScenes: Boolean = BuildConfig.DEMO_DIRECTOR,
        ): LaunchRequest {
            if (intent == null) return PLAIN
            return try {
                val share = intent.action == Intent.ACTION_SEND
                LaunchRequest(
                    action = intent.action,
                    dataString = intent.dataString,
                    type = intent.type,
                    // Read first and whatever the action: on 10 to 12L this read unparcels every value, so a bad one
                    // throws here, inside the catch, even on a launch that carries no route.
                    route = intent.getStringExtra(MainActivity.EXTRA_ROUTE)?.takeUnless { it.startsWith(PTT_ROUTES, ignoreCase = true) },
                    text = if (share) intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() else null,
                    stream =
                        if (share) IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.toString() else null,
                    demoRoute = if (demoRoutes) intent.getStringExtra(EXTRA_DEMO_ROUTE) else null,
                    demoScene = if (demoScenes) intent.getStringExtra(EXTRA_DEMO_SCENE) else null,
                )
            } catch (
                // A parcel's own failure, a `Serializable`'s wrapped one, a malformed text's: whatever a value throws.
                @Suppress("TooGenericExceptionCaught") e: RuntimeException,
            ) {
                unreadable(intent, e)
            } catch (e: StackOverflowError) {
                // A value nested deeper than the main thread's stack (an `Object[]` in an `Object[]`, thousands deep, fits
                // in one transaction): the read recurses once per level. The stack has unwound by the time it lands here.
                unreadable(intent, e)
            }
        }

        private fun unreadable(
            intent: Intent,
            e: Throwable,
        ): LaunchRequest {
            Log.w(TAG, "extras that would not read: taken as a plain launch", e)
            intent.replaceExtras(null as Bundle?)
            return PLAIN
        }
    }
}
