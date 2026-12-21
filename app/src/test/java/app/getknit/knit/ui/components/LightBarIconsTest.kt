package app.getknit.knit.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A black screen draws the system bars' icons light while it shows, with the navigation bar's contrast scrim off, and
 * puts back what the app had (a light theme's dark icons) once it goes.
 */
@RunWith(AndroidJUnit4::class)
class LightBarIconsTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val window get() = compose.activity.window
    private val bars: WindowInsetsControllerCompat get() = WindowCompat.getInsetsController(window, window.decorView)

    @Test
    fun theIconsAreLightWhileItShowsAndWhatTheAppHadIsPutBackWhenItGoes() {
        compose.runOnUiThread {
            bars.isAppearanceLightStatusBars = true
            bars.isAppearanceLightNavigationBars = false
            window.isNavigationBarContrastEnforced = true
        }
        var shown by mutableStateOf(true)
        compose.setContent { if (shown) LightBarIcons() }
        compose.waitForIdle()

        assertFalse(bars.isAppearanceLightStatusBars)
        assertFalse(bars.isAppearanceLightNavigationBars)
        assertFalse(window.isNavigationBarContrastEnforced)

        shown = false
        compose.waitForIdle()

        // What was saved, not a constant: the navigation bar's light icons were already off.
        assertTrue(bars.isAppearanceLightStatusBars)
        assertFalse(bars.isAppearanceLightNavigationBars)
        assertTrue(window.isNavigationBarContrastEnforced)
    }
}
