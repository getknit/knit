package app.getknit.knit.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.ui.theme.Appearance
import app.getknit.knit.ui.theme.ChatPattern
import app.getknit.knit.ui.theme.ChatTextSize
import app.getknit.knit.ui.theme.ColorPalette
import app.getknit.knit.ui.theme.KnitTheme
import app.getknit.knit.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings › Appearance (GitHub #17): each control shows the stored choice and reports a new one. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppearanceScreenContentTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private fun render(
        appearance: Appearance = Appearance.Default,
        themeMode: ThemeMode = ThemeMode.System,
        onSelectThemeMode: (ThemeMode) -> Unit = {},
        onSelectPalette: (ColorPalette) -> Unit = {},
        onTogglePureBlack: (Boolean) -> Unit = {},
        onSelectTextSize: (ChatTextSize) -> Unit = {},
        onSelectPattern: (ChatPattern) -> Unit = {},
        showThemeMode: Boolean = true,
        showWallpaper: Boolean = false,
    ) {
        compose.setContent {
            KnitTheme(appearance = appearance) {
                AppearanceScreenContent(
                    appearance = appearance,
                    themeMode = themeMode,
                    onBack = {},
                    onSelectThemeMode = onSelectThemeMode,
                    onSelectPalette = onSelectPalette,
                    onTogglePureBlack = onTogglePureBlack,
                    onSelectTextSize = onSelectTextSize,
                    onSelectPattern = onSelectPattern,
                    showThemeMode = showThemeMode,
                    showWallpaper = showWallpaper,
                )
            }
        }
    }

    @Test
    fun theThemeRowStartsOnSystemAndReportsAPin() {
        var picked: ThemeMode? = null
        render(onSelectThemeMode = { picked = it })
        compose.onNodeWithTag("appearance_theme_mode").performScrollTo()
        compose.onNodeWithText("System").assertIsSelected()
        compose.onNodeWithText("Dark").performClick()
        assertEquals(ThemeMode.Dark, picked)
    }

    @Test
    fun theThemeRowShowsThePinnedMode() {
        render(themeMode = ThemeMode.Light)
        compose.onNodeWithTag("appearance_theme_mode").performScrollTo()
        compose.onNodeWithText("Light").assertIsSelected()
    }

    /** Below API 31 there is no per-app night mode, so the control is absent rather than dead. */
    @Test
    fun theThemeRowIsAbsentWhereThePlatformCannotDoIt() {
        render(showThemeMode = false)
        compose.onNodeWithTag("appearance_theme_mode").assertDoesNotExist()
        compose.onNodeWithTag("appearance_palette").assertExists()
    }

    @Test
    fun thePaletteShowsTheStoredChoiceAndReportsANewOne() {
        var picked: ColorPalette? = null
        render(appearance = Appearance(palette = ColorPalette.Ocean), onSelectPalette = { picked = it })
        compose.onNodeWithTag("appearance_palette_Ocean").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("appearance_palette_Amber").performScrollTo().performClick()
        assertEquals(ColorPalette.Amber, picked)
    }

    /** The wallpaper swatch replaces the old Material You switch, and like it shows only where Material You exists. */
    @Test
    fun theWallpaperSwatchShowsOnlyWhereThePlatformCanDoIt() {
        render(showWallpaper = false)
        compose.onNodeWithTag("appearance_palette_Wallpaper").assertDoesNotExist()
    }

    @Test
    fun theWallpaperSwatchIsOfferedWhereThePlatformCanDoIt() {
        var picked: ColorPalette? = null
        render(showWallpaper = true, onSelectPalette = { picked = it })
        compose.onNodeWithTag("appearance_palette_Wallpaper").performScrollTo().performClick()
        assertEquals(ColorPalette.Wallpaper, picked)
    }

    @Test
    fun pureBlackIsOffByDefaultAndTogglesOn() {
        var toggled: Boolean? = null
        render(onTogglePureBlack = { toggled = it })
        compose
            .onNodeWithTag("appearance_pure_black")
            .performScrollTo()
            .assertIsOff()
            .performClick()
        assertEquals(true, toggled)
    }

    @Test
    fun pureBlackShowsOnWhenStored() {
        render(appearance = Appearance(pureBlack = true))
        compose.onNodeWithTag("appearance_pure_black").performScrollTo().assertIsOn()
    }

    @Test
    fun theTextSizeStartsOnDefaultAndReportsAPick() {
        var picked: ChatTextSize? = null
        render(onSelectTextSize = { picked = it })
        compose.onNodeWithTag("appearance_text_size").performScrollTo()
        compose.onNodeWithText("Default").assertIsSelected()
        compose.onNodeWithText("Larger").performClick()
        assertEquals(ChatTextSize.Larger, picked)
    }

    @Test
    fun thePatternShowsTheStoredChoiceAndReportsANewOne() {
        var picked: ChatPattern? = null
        render(appearance = Appearance(pattern = ChatPattern.Dots), onSelectPattern = { picked = it })
        compose.onNodeWithTag("appearance_pattern_Dots").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("appearance_pattern_None").performScrollTo().performClick()
        assertEquals(ChatPattern.None, picked)
    }

    private fun top(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().top

    private fun left(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().left

    // Six palettes where five fit across (a 360 dp phone, where "Wallpaper" sets the cell): three and three, the second
    // row under the first, rather than five and a Wallpaper alone on a line of its own.
    @Test
    @Config(qualifiers = "w360dp-h1600dp-mdpi")
    fun palettesThatDoNotAllFitSplitIntoEvenRows() {
        render(showWallpaper = true)
        val first = listOf("Coral", "Ocean", "Teal").map { top("appearance_palette_$it") }
        val second = listOf("Violet", "Amber", "Wallpaper").map { top("appearance_palette_$it") }
        assertEquals("the first three share a row", 1, first.distinct().size)
        assertEquals("the last three share a row", 1, second.distinct().size)
        assertTrue("the second row is under the first", second[0] > first[0])
        assertEquals("the rows keep their columns", left("appearance_palette_Coral"), left("appearance_palette_Violet"))
    }

    @Test
    @Config(qualifiers = "w600dp-h1600dp-mdpi")
    fun palettesThatAllFitShareOneRow() {
        render(showWallpaper = true)
        val tops = ColorPalette.entries.map { top("appearance_palette_${it.name}") }
        assertEquals(1, tops.distinct().size)
    }

    // Five patterns at 72 dp apiece wrapped four and one on a 360 dp phone; a cell now takes only what its tile or its
    // label needs.
    @Test
    @Config(qualifiers = "w360dp-h1600dp-mdpi")
    fun theFivePatternsShareOneRowOnAPhone() {
        render()
        val tops = ChatPattern.entries.map { top("appearance_pattern_${it.name}") }
        assertEquals(1, tops.distinct().size)
    }

    /** Pure black is a dark-theme choice: stored on, it leaves the light theme's background alone. */
    @Test
    fun pureBlackAppliesOnlyWhileTheThemeIsDark() {
        var light: Color? = null
        var dark: Color? = null
        compose.setContent {
            KnitTheme(darkTheme = false, appearance = Appearance(pureBlack = true)) { light = MaterialTheme.colorScheme.background }
            KnitTheme(darkTheme = true, appearance = Appearance(pureBlack = true)) { dark = MaterialTheme.colorScheme.background }
        }
        compose.waitForIdle()
        assertEquals(Color.Black, dark)
        assertNotEquals(Color.Black, light)
    }
}
