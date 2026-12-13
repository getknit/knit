package app.getknit.knit.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.ui.theme.Appearance
import app.getknit.knit.ui.theme.ChatPattern
import app.getknit.knit.ui.theme.ChatTextSize
import app.getknit.knit.ui.theme.ColorPalette
import app.getknit.knit.ui.theme.ThemeMode
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Settings › Appearance (GitHub #17): light or dark, the accent palette, pure black, chat text size and the chat
 * pattern, each persisted the moment it is touched. `ThemePreferences` carries the stored choices to `KnitTheme`, so
 * the whole app, this screen's sample included, re-draws as the user picks.
 */
class AppearanceViewModel(
    private val settings: SettingsStore,
) : ViewModel() {
    val appearance: StateFlow<Appearance> =
        settings.appearance.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Appearance.Default)

    /**
     * Read from the store rather than from the configuration so the selector shows what the *user* chose: a device in
     * dark mode with the mode left on [ThemeMode.System] must not read back as [ThemeMode.Dark].
     */
    val themeMode: StateFlow<ThemeMode> =
        settings.themeMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThemeMode.System)

    /**
     * Persist the choice; `ThemePreferences` collects it and hands it to the platform, which applies it as a
     * configuration change — so this Activity is recreated, exactly as it is when the system's own dark-theme switch
     * is flipped.
     */
    fun setThemeMode(value: ThemeMode) {
        viewModelScope.launch { settings.setThemeMode(value) }
    }

    fun setPalette(value: ColorPalette) {
        viewModelScope.launch { settings.setColorPalette(value) }
    }

    fun setPureBlack(value: Boolean) {
        viewModelScope.launch { settings.setPureBlack(value) }
    }

    fun setTextSize(value: ChatTextSize) {
        viewModelScope.launch { settings.setChatTextSize(value) }
    }

    fun setPattern(value: ChatPattern) {
        viewModelScope.launch { settings.setChatPattern(value) }
    }
}
