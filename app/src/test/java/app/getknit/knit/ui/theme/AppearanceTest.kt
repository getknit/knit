package app.getknit.knit.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The appearance presets (GitHub #17): stored names read back totally, the old Material You switch maps onto
 * the palette, and every generated scheme, in both modes and on pure black, clears the floors Coral's do.
 */
class AppearanceTest {
    @Test
    fun storedNamesReadBackAndAnythingElseIsTheDefault() {
        ColorPalette.entries.forEach { assertEquals(it, ColorPalette.of(it.name)) }
        ChatTextSize.entries.forEach { assertEquals(it, ChatTextSize.of(it.name)) }
        ChatPattern.entries.forEach { assertEquals(it, ChatPattern.of(it.name)) }
        assertEquals(ColorPalette.Coral, ColorPalette.of("Graphite"))
        assertEquals(ChatTextSize.Default, ChatTextSize.of(""))
        assertEquals(ChatPattern.None, ChatPattern.of(null))
    }

    @Test
    fun theOldMaterialYouSwitchReadsAsTheWallpaperPaletteUntilAPaletteIsStored() {
        assertEquals(ColorPalette.Coral, ColorPalette.of(null, legacyDynamic = false))
        assertEquals(ColorPalette.Wallpaper, ColorPalette.of(null, legacyDynamic = true))
        // Once a palette is stored the old switch no longer counts.
        assertEquals(ColorPalette.Ocean, ColorPalette.of("Ocean", legacyDynamic = true))
        assertEquals(ColorPalette.Coral, ColorPalette.of("Coral", legacyDynamic = true))
    }

    /** What `KnitTheme` and the shade draw: Wallpaper needs Material You, so below API 31 the brand stands in. */
    @Test
    fun wallpaperDrawsCoralWhereThePlatformHasNoMaterialYou() {
        assertEquals(ColorPalette.Coral, ColorPalette.Wallpaper.drawn(dynamicSupported = false))
        assertEquals(ColorPalette.Wallpaper, ColorPalette.Wallpaper.drawn(dynamicSupported = true))
        ColorPalette.entries.filter { it != ColorPalette.Wallpaper }.forEach { palette ->
            assertEquals(palette, palette.drawn(dynamicSupported = false))
            assertEquals(palette, palette.drawn(dynamicSupported = true))
        }
    }

    @Test
    fun wallpapersStaticStandInIsTheBrandScheme() {
        listOf(false, true).forEach { dark ->
            assertSame(staticSchemeFor(ColorPalette.Coral, dark), staticSchemeFor(ColorPalette.Wallpaper, dark))
        }
        assertSame(LightColorScheme, staticSchemeFor(ColorPalette.Coral, dark = false))
        assertSame(DarkColorScheme, staticSchemeFor(ColorPalette.Coral, dark = true))
    }

    @Test
    fun everySchemeClearsTextContrastOnItsOwnContainers() {
        allSchemes().forEach { (name, s) ->
            listOf(
                "onPrimary/primary" to (s.onPrimary to s.primary),
                "onPrimaryContainer/primaryContainer" to (s.onPrimaryContainer to s.primaryContainer),
                "onSecondaryContainer/secondaryContainer" to (s.onSecondaryContainer to s.secondaryContainer),
                "onSurface/surface" to (s.onSurface to s.surface),
                "onBackground/background" to (s.onBackground to s.background),
                "onSurfaceVariant/surfaceVariant" to (s.onSurfaceVariant to s.surfaceVariant),
                "onSurface/surfaceContainerHighest" to (s.onSurface to s.surfaceContainerHighest),
            ).forEach { (pair, colours) ->
                val ratio = contrastRatio(colours.first, colours.second)
                assertTrue("$name $pair is %.2f:1, under %.1f:1".format(ratio, MIN_TEXT_CONTRAST), ratio >= MIN_TEXT_CONTRAST)
            }
        }
    }

    @Test
    fun everyAccentAndThePinnedGreenStandOffTheBackground() {
        allSchemes().forEach { (name, s) ->
            val positive = if (name.contains("dark")) DarkSemanticColors.positive else LightSemanticColors.positive
            listOf("primary" to s.primary, "positive" to positive, "outline" to s.outline).forEach { (role, colour) ->
                val ratio = contrastRatio(colour, s.background)
                assertTrue(
                    "$name $role on background is %.2f:1, under %.1f:1".format(ratio, MIN_GRAPHIC_CONTRAST),
                    ratio >= MIN_GRAPHIC_CONTRAST,
                )
            }
        }
    }

    /** A green accent would compete with the online dot and the verified shield (ADR 2026-09.m9h8). */
    @Test
    fun noPresetAccentSitsNearThePositiveGreen() {
        ColorPalette.entries.filter { it != ColorPalette.Coral && it != ColorPalette.Wallpaper }.forEach { palette ->
            listOf(false to LightSemanticColors.positive, true to DarkSemanticColors.positive).forEach { (dark, positive) ->
                val primary = staticSchemeFor(palette, dark).primary
                val gap = hueDistance(hueOf(primary), hueOf(positive))
                assertTrue("$palette (dark=$dark) primary sits ${gap.toInt()}° from the positive green", gap >= MIN_HUE_GAP)
            }
        }
    }

    /** `error` and the tertiary (positive) family are pinned by name in the generator, never generated. */
    @Test
    fun presetsKeepThePinnedFamilies() {
        ColorPalette.entries.forEach { palette ->
            listOf(false, true).forEach { dark ->
                val s = staticSchemeFor(palette, dark)
                val brand = staticSchemeFor(ColorPalette.Coral, dark)
                assertEquals("$palette error", brand.error, s.error)
                assertEquals("$palette tertiary", brand.tertiary, s.tertiary)
                assertEquals("$palette tertiaryContainer", brand.tertiaryContainer, s.tertiaryContainer)
            }
        }
    }

    @Test
    fun pureBlackBlackensThePageAndKeepsContainersApartAndTheIncomingBubble() {
        ColorPalette.entries.forEach { palette ->
            val base = staticSchemeFor(palette, dark = true)
            val black = base.pureBlack()
            assertEquals(Color.Black, black.background)
            assertEquals(Color.Black, black.surface)
            assertEquals("$palette incoming bubble", base.surfaceVariant, black.surfaceVariant)
            val steps =
                listOf(
                    black.surfaceContainerLowest,
                    black.surfaceContainerLow,
                    black.surfaceContainer,
                    black.surfaceContainerHigh,
                    black.surfaceContainerHighest,
                ).map(::relativeLuminance)
            assertEquals("containers step up from black", steps.sorted(), steps)
            assertEquals("no two containers are the same", steps.size, steps.distinct().size)
        }
    }

    @Test
    fun textScalesItsSizeAndLineHeightAndLeavesUnspecifiedAlone() {
        val style = TextStyle(fontSize = 16.sp, lineHeight = 24.sp)
        assertSame(style, style.scaledBy(ChatTextSize.Default.scale))
        val larger = style.scaledBy(ChatTextSize.Larger.scale)
        assertEquals(16f * 1.3f, larger.fontSize.value, 0.001f)
        assertEquals(24f * 1.3f, larger.lineHeight.value, 0.001f)
        val bare = TextStyle(fontSize = 16.sp).scaledBy(ChatTextSize.Small.scale)
        assertEquals(TextUnit.Unspecified, bare.lineHeight)
    }

    private fun allSchemes(): List<Pair<String, ColorScheme>> =
        ColorPalette.entries.filter { it != ColorPalette.Wallpaper }.flatMap { palette ->
            listOf(
                "$palette light" to staticSchemeFor(palette, dark = false),
                "$palette dark" to staticSchemeFor(palette, dark = true),
                "$palette dark pure-black" to staticSchemeFor(palette, dark = true).pureBlack(),
            )
        }

    private companion object {
        const val MIN_TEXT_CONTRAST = 4.5
        const val MIN_GRAPHIC_CONTRAST = 3.0
        const val MIN_HUE_GAP = 30f

        // Hand-rolled for ColorSchemeTest's reason: android.graphics.Color reads back 0 on this JVM.
        fun rgb(color: Color): Triple<Int, Int, Int> {
            val argb = color.toArgb()
            return Triple((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF)
        }

        fun relativeLuminance(color: Color): Double {
            val (r, g, b) = rgb(color)

            fun channel(c: Int): Double {
                val n = c / 255.0
                return if (n <= 0.03928) n / 12.92 else Math.pow((n + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
        }

        fun contrastRatio(
            a: Color,
            b: Color,
        ): Double {
            val la = relativeLuminance(a)
            val lb = relativeLuminance(b)
            return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
        }

        fun hueOf(color: Color): Float {
            val (r, g, b) = rgb(color)
            val rf = r / 255f
            val gf = g / 255f
            val bf = b / 255f
            val hi = max(rf, max(gf, bf))
            val lo = min(rf, min(gf, bf))
            val d = hi - lo
            if (d == 0f) return 0f
            val h =
                when (hi) {
                    rf -> 60f * (((gf - bf) / d) % 6f)
                    gf -> 60f * (((bf - rf) / d) + 2f)
                    else -> 60f * (((rf - gf) / d) + 4f)
                }
            return (h + 360f) % 360f
        }

        fun hueDistance(
            a: Float,
            b: Float,
        ): Float {
            val d = abs(a - b) % 360f
            return if (d > 180f) 360f - d else d
        }
    }
}
