package app.getknit.knit.notifications

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.ui.theme.Appearance
import app.getknit.knit.ui.theme.ColorPalette
import app.getknit.knit.ui.theme.ThemePreferences
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The palette's word in a conversation shortcut's fingerprint (ADR 2026-12.8rpk). Coral keeps the word it had before
 * presets existed, so no shortcut repaints on the update; a preset has its own, so photo-less shortcuts repaint when the
 * palette changes.
 */
@RunWith(AndroidJUnit4::class)
class NotificationAvatarsPaletteTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val appearance = MutableStateFlow(Appearance.Default)
    private val themePrefs = mockk<ThemePreferences> { every { appearance } returns this@NotificationAvatarsPaletteTest.appearance }
    private val avatars = NotificationAvatars(app, themePrefs)

    @Test
    fun coralKeepsTheWordShortcutsWereFingerprintedWith() {
        assertEquals("static", avatars.paletteKey())
    }

    @Test
    fun aPresetHasItsOwnWordSoTheShortcutsRepaintWhenItChanges() {
        appearance.value = Appearance(palette = ColorPalette.Ocean)
        assertEquals("ocean", avatars.paletteKey())
        appearance.value = Appearance(palette = ColorPalette.Violet)
        assertEquals("violet", avatars.paletteKey())
        appearance.value = Appearance(palette = ColorPalette.Coral)
        assertEquals("static", avatars.paletteKey())
    }

    /** Pure black, the text size and the pattern do not touch an avatar, so they must not repaint a shortcut either. */
    @Test
    fun choicesThatDrawNoAvatarLeaveTheWordAlone() {
        appearance.value = Appearance(pureBlack = true)
        assertEquals("static", avatars.paletteKey())
    }
}
