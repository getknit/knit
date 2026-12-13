package app.getknit.knit.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import app.getknit.knit.ui.theme.ColorPalette
import app.getknit.knit.ui.theme.contrastRatio
import app.getknit.knit.ui.theme.pureBlack
import app.getknit.knit.ui.theme.staticSchemeFor
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The chat pattern's legibility bound (GitHub #17): text drawn straight on the chat background — day separators,
 * notices, a sticker's sender — must keep its contrast over the darkest pixel of the pattern, in every static palette,
 * light, dark and pure black. The pattern's darkest pixel is its ink (`onSurface` at [PatternStrength.Chat]'s alpha)
 * composited over the background. The picker's tile draws the same pattern far stronger, to be seen rather than read
 * over.
 */
class ChatPatternTest {
    @Test
    fun textOnTheChatBackgroundKeepsItsContrastOverThePattern() {
        ColorPalette.entries.filter { it != ColorPalette.Wallpaper }.forEach { palette ->
            listOf(
                "light" to staticSchemeFor(palette, dark = false),
                "dark" to staticSchemeFor(palette, dark = true),
                "pure black" to staticSchemeFor(palette, dark = true).pureBlack(),
            ).forEach { (mode, scheme) ->
                val dark = isDarkBackground(scheme.background)
                val worst = scheme.onSurface.copy(alpha = PatternStrength.Chat.alpha(dark)).compositeOver(scheme.background)
                listOf("onSurface" to scheme.onSurface, "onSurfaceVariant" to scheme.onSurfaceVariant).forEach { (role, text) ->
                    val ratio = contrastRatio(text, worst)
                    assertTrue("$palette $mode: $role over the pattern is %.2f:1, under 4.5:1".format(ratio), ratio >= TEXT_FLOOR)
                }
            }
        }
    }

    // The faint chat ink (about 1.1:1 on its background) left the picker's tiles nearly blank; the picker's own ink must
    // stand out from the tile's background like a hairline drawing, in every palette and mode.
    @Test
    fun thePickersTileShowsItsPatternPlainly() {
        ColorPalette.entries.filter { it != ColorPalette.Wallpaper }.forEach { palette ->
            listOf(
                "light" to staticSchemeFor(palette, dark = false),
                "dark" to staticSchemeFor(palette, dark = true),
                "pure black" to staticSchemeFor(palette, dark = true).pureBlack(),
            ).forEach { (mode, scheme) ->
                val dark = isDarkBackground(scheme.background)
                val ink = scheme.onSurface.copy(alpha = PatternStrength.Picker.alpha(dark)).compositeOver(scheme.background)
                val ratio = contrastRatio(ink, scheme.background)
                assertTrue("$palette $mode: the picker's pattern is %.2f:1, under 2:1".format(ratio), ratio >= PICKER_FLOOR)
            }
        }
    }

    @Test
    fun theDarkJudgementFollowsTheBackground() {
        assertTrue(isDarkBackground(Color.Black))
        assertTrue(isDarkBackground(staticSchemeFor(ColorPalette.Coral, dark = true).background))
        assertTrue(!isDarkBackground(staticSchemeFor(ColorPalette.Coral, dark = false).background))
    }

    private companion object {
        const val TEXT_FLOOR = 4.5f
        const val PICKER_FLOOR = 2f
    }
}
