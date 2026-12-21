package app.getknit.knit.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * Light system-bar icons while a screen drawn black whatever the theme shows (the photo editor, the Cover faces review),
 * put back as they were when it goes. In a light theme the icons are dark, and on black the clock, the battery and the
 * navigation buttons could not be seen. The navigation bar's contrast scrim is off meanwhile: on 3-button navigation it
 * is light in a light theme, and light buttons on it could not be seen either. Nothing outside an activity (a preview).
 */
@Composable
fun LightBarIcons() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = view.context.activity()?.window ?: return@DisposableEffect onDispose {}
        val bars = WindowCompat.getInsetsController(window, view)
        val status = bars.isAppearanceLightStatusBars
        val navigation = bars.isAppearanceLightNavigationBars
        val contrast = window.isNavigationBarContrastEnforced
        bars.isAppearanceLightStatusBars = false
        bars.isAppearanceLightNavigationBars = false
        window.isNavigationBarContrastEnforced = false
        onDispose {
            bars.isAppearanceLightStatusBars = status
            bars.isAppearanceLightNavigationBars = navigation
            window.isNavigationBarContrastEnforced = contrast
        }
    }
}

private tailrec fun Context.activity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.activity()
        else -> null
    }
