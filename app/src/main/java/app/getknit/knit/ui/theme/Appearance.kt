package app.getknit.knit.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.isSpecified

/**
 * The accent the app is drawn in (GitHub #17). [Coral] is the brand and the default; the four after it are
 * generated from one seed each (`scripts/gen-color-scheme.py --presets`, `PresetSchemes.kt`); [Wallpaper] is
 * Material You, which before this was a switch of its own (ADR 2026-09.m9h8).
 *
 * The user's own bubble is `primaryContainer`, so it follows the accent; there is no separate bubble colour.
 *
 * Stored by name, never by ordinal, so reordering the constants cannot re-theme an install.
 */
enum class ColorPalette {
    Coral,
    Ocean,
    Teal,
    Violet,
    Amber,
    Wallpaper,
    ;

    companion object {
        /**
         * The stored name, read back. Absent means whatever the old Material You switch said, so an install
         * (or a restored backup) from before the palette existed keeps its colours; anything unrecognised
         * means [Coral].
         */
        fun of(
            stored: String?,
            legacyDynamic: Boolean = false,
        ): ColorPalette =
            if (stored == null) {
                if (legacyDynamic) Wallpaper else Coral
            } else {
                entries.firstOrNull { it.name == stored } ?: Coral
            }
    }
}

/** How large message text is drawn in a chat. Only the body: names, times and the composer keep their size. */
@Suppress("MagicNumber") // the four steps themselves
enum class ChatTextSize(
    val scale: Float,
) {
    Small(0.875f),
    Default(1f),
    Large(1.15f),
    Larger(1.3f),
    ;

    companion object {
        fun of(stored: String?): ChatTextSize = entries.firstOrNull { it.name == stored } ?: Default
    }
}

/** The faint tiled pattern behind a chat's messages. Static vectors bundled with the app; [None] is the default. */
enum class ChatPattern {
    None,
    Dots,
    Stitch,
    Waves,
    Grid,
    ;

    companion object {
        fun of(stored: String?): ChatPattern = entries.firstOrNull { it.name == stored } ?: None
    }
}

/** Every appearance choice, read as one value so the theme can warm it once (see [ThemePreferences]). */
@Immutable
data class Appearance(
    val palette: ColorPalette = ColorPalette.Coral,
    /** Black instead of the near-black dark surfaces. Applies only while the theme is dark. */
    val pureBlack: Boolean = false,
    val textSize: ChatTextSize = ChatTextSize.Default,
    val pattern: ChatPattern = ChatPattern.None,
) {
    companion object {
        val Default = Appearance()
    }
}

/** The part of [Appearance] only a chat reads, provided by [KnitTheme] so no screen threads it through. */
@Immutable
data class ChatAppearance(
    val textSize: ChatTextSize = ChatTextSize.Default,
    val pattern: ChatPattern = ChatPattern.None,
)

/** `static`: it changes only when the user picks something on the Appearance screen. */
val LocalChatAppearance = staticCompositionLocalOf { ChatAppearance() }

/** This style at [scale] times its size, line height included; an unspecified unit stays unspecified. */
fun TextStyle.scaledBy(scale: Float): TextStyle =
    if (scale == 1f) {
        this
    } else {
        copy(
            fontSize = if (fontSize.isSpecified) fontSize * scale else fontSize,
            lineHeight = if (lineHeight.isSpecified) lineHeight * scale else lineHeight,
        )
    }

/**
 * The palette this device actually draws: [ColorPalette.Wallpaper] needs Material You (API 31), so below it
 * the brand stands in. A backup from a newer phone restored onto an API 29–30 one lands here.
 */
internal fun ColorPalette.drawn(dynamicSupported: Boolean = DYNAMIC_COLOR_SUPPORTED): ColorPalette =
    if (this == ColorPalette.Wallpaper && !dynamicSupported) ColorPalette.Coral else this

/**
 * The static scheme for [palette] in this mode. [ColorPalette.Wallpaper] has no static scheme, so it answers
 * Coral's: that is what a phone below API 31 draws when a restored backup asked for the wallpaper.
 */
internal fun staticSchemeFor(
    palette: ColorPalette,
    dark: Boolean,
): ColorScheme =
    when (palette) {
        ColorPalette.Coral, ColorPalette.Wallpaper -> if (dark) DarkColorScheme else LightColorScheme
        ColorPalette.Ocean -> if (dark) OceanDarkColorScheme else OceanLightColorScheme
        ColorPalette.Teal -> if (dark) TealDarkColorScheme else TealLightColorScheme
        ColorPalette.Violet -> if (dark) VioletDarkColorScheme else VioletLightColorScheme
        ColorPalette.Amber -> if (dark) AmberDarkColorScheme else AmberLightColorScheme
    }

/**
 * This dark scheme on true black, for OLED screens. The background and the lowest surfaces go to black; the
 * containers above them step through near-blacks, so a card, a sheet or a menu still stands off the page.
 * `surfaceVariant`, the incoming bubble, is left alone so it keeps its tint.
 */
internal fun ColorScheme.pureBlack(): ColorScheme =
    copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceDim = Color.Black,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = PureBlackContainerLow,
        surfaceContainer = PureBlackContainer,
        surfaceContainerHigh = PureBlackContainerHigh,
        surfaceContainerHighest = PureBlackContainerHighest,
        surfaceBright = PureBlackContainerHighest,
    )

private val PureBlackContainerLow = Color(0xFF0B0B0B)
private val PureBlackContainer = Color(0xFF121212)
private val PureBlackContainerHigh = Color(0xFF1A1A1A)
private val PureBlackContainerHighest = Color(0xFF222222)
