package app.getknit.knit.ui.settings

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.getknit.knit.R
import app.getknit.knit.ui.chat.ChatRow
import app.getknit.knit.ui.chat.MessageBubble
import app.getknit.knit.ui.chat.chatPattern
import app.getknit.knit.ui.components.BarTitle
import app.getknit.knit.ui.preview.KnitPreview
import app.getknit.knit.ui.preview.PREVIEW_NOW
import app.getknit.knit.ui.theme.Appearance
import app.getknit.knit.ui.theme.ChatPattern
import app.getknit.knit.ui.theme.ChatTextSize
import app.getknit.knit.ui.theme.ColorPalette
import app.getknit.knit.ui.theme.DYNAMIC_COLOR_SUPPORTED
import app.getknit.knit.ui.theme.THEME_MODE_SUPPORTED
import app.getknit.knit.ui.theme.ThemeMode
import app.getknit.knit.ui.theme.staticSchemeFor
import org.koin.androidx.compose.koinViewModel

/**
 * Settings › Appearance (GitHub #17): light or dark, the accent palette, pure black, chat text size and the chat
 * pattern, under a sample conversation that re-draws as each choice is made. Everything is local to this phone and
 * persists the moment it is touched.
 */
@Composable
fun AppearanceScreen(
    onBack: () -> Unit,
    viewModel: AppearanceViewModel = koinViewModel(),
) {
    val appearance by viewModel.appearance.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    AppearanceScreenContent(
        appearance = appearance,
        themeMode = themeMode,
        onBack = onBack,
        onSelectThemeMode = viewModel::setThemeMode,
        onSelectPalette = viewModel::setPalette,
        onTogglePureBlack = viewModel::setPureBlack,
        onSelectTextSize = viewModel::setTextSize,
        onSelectPattern = viewModel::setPattern,
    )
}

@Composable
internal fun AppearanceScreenContent(
    appearance: Appearance,
    themeMode: ThemeMode,
    onBack: () -> Unit,
    onSelectThemeMode: (ThemeMode) -> Unit = {},
    onSelectPalette: (ColorPalette) -> Unit = {},
    onTogglePureBlack: (Boolean) -> Unit = {},
    onSelectTextSize: (ChatTextSize) -> Unit = {},
    onSelectPattern: (ChatPattern) -> Unit = {},
    // Hidden rather than disabled below API 31, as they were on Settings: a control that can never move needs a reason
    // next to it, and there is nowhere here to put one. Parameters so both cases are previewable and testable.
    showThemeMode: Boolean = THEME_MODE_SUPPORTED,
    showWallpaper: Boolean = DYNAMIC_COLOR_SUPPORTED,
) {
    Scaffold(
        modifier = Modifier.testTag("screen_appearance"),
        topBar = {
            TopAppBar(
                title = { BarTitle(stringResource(R.string.settings_appearance_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AppearanceSample(pattern = appearance.pattern)
            if (showThemeMode) {
                ThemeModeRow(selected = themeMode, onSelect = onSelectThemeMode, modifier = Modifier.testTag("appearance_theme_mode"))
            }
            PaletteRow(
                selected = appearance.palette,
                onSelect = onSelectPalette,
                showWallpaper = showWallpaper,
                modifier = Modifier.testTag("appearance_palette"),
            )
            ToggleRow(
                title = stringResource(R.string.appearance_pure_black_title),
                subtitle = stringResource(R.string.appearance_pure_black_subtitle),
                enabled = appearance.pureBlack,
                onToggle = onTogglePureBlack,
                modifier = Modifier.testTag("appearance_pure_black"),
            )
            ChoiceRow(
                title = stringResource(R.string.appearance_text_size_title),
                subtitle = stringResource(R.string.appearance_text_size_subtitle),
                choices = TEXT_SIZES,
                selected = appearance.textSize,
                onSelect = onSelectTextSize,
                modifier = Modifier.testTag("appearance_text_size"),
            )
            PatternRow(selected = appearance.pattern, onSelect = onSelectPattern, modifier = Modifier.testTag("appearance_pattern"))
        }
    }
}

/**
 * Two real bubbles, theirs and mine, on the chat's own background and pattern, so the palette, the text size and the
 * pattern are judged where they will be seen. A picture, not a conversation: it takes no touch, and a screen reader
 * hears one label rather than two messages nobody sent.
 */
@Composable
private fun AppearanceSample(pattern: ChatPattern) {
    val description = stringResource(R.string.appearance_sample_description)
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.background)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                .chatPattern(pattern)
                .clearAndSetSemantics { contentDescription = description }
                .testTag("appearance_sample"),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SampleBubble(
                ChatRow(
                    id = "sample-theirs",
                    body = stringResource(R.string.appearance_sample_theirs),
                    mine = false,
                    senderName = "Ada",
                    senderNodeId = "node-sample",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 3 * 60_000L,
                    received = true,
                ),
            )
            SampleBubble(
                ChatRow(
                    id = "sample-mine",
                    body = stringResource(R.string.appearance_sample_mine),
                    mine = true,
                    senderName = "You",
                    senderNodeId = "node-self",
                    avatarHash = null,
                    sentAt = PREVIEW_NOW - 2 * 60_000L,
                    received = true,
                ),
            )
        }
        // Swallows every touch, so the sample's long-press menu and taps never open.
        Box(
            Modifier.matchParentSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            },
        )
    }
}

@Composable
private fun SampleBubble(row: ChatRow) =
    MessageBubble(
        row = row,
        now = PREVIEW_NOW,
        showSenderName = false,
        onImageClick = {},
        onOpenProfile = {},
        onReact = { _, _ -> },
        canReact = false,
        canReply = false,
        onDelete = {},
        onBlock = {},
        onCopy = {},
    )

/** The light/dark choice: the theme's [ChoiceRow]. */
@Composable
internal fun ThemeModeRow(
    selected: ThemeMode,
    onSelect: (ThemeMode) -> Unit,
    modifier: Modifier = Modifier,
) = ChoiceRow(
    title = stringResource(R.string.settings_theme_title),
    subtitle = stringResource(R.string.settings_theme_subtitle),
    choices = THEME_MODES,
    selected = selected,
    onSelect = onSelect,
    modifier = modifier,
)

/** The three choices in the order they read, each with the string that names it. */
private val THEME_MODES =
    listOf(
        ThemeMode.System to R.string.settings_theme_system,
        ThemeMode.Light to R.string.settings_theme_light,
        ThemeMode.Dark to R.string.settings_theme_dark,
    )

private val TEXT_SIZES =
    listOf(
        ChatTextSize.Small to R.string.appearance_text_small,
        ChatTextSize.Default to R.string.appearance_text_default,
        ChatTextSize.Large to R.string.appearance_text_large,
        ChatTextSize.Larger to R.string.appearance_text_larger,
    )

private fun ColorPalette.label(): Int =
    when (this) {
        ColorPalette.Coral -> R.string.appearance_palette_coral
        ColorPalette.Ocean -> R.string.appearance_palette_ocean
        ColorPalette.Teal -> R.string.appearance_palette_teal
        ColorPalette.Violet -> R.string.appearance_palette_violet
        ColorPalette.Amber -> R.string.appearance_palette_amber
        ColorPalette.Wallpaper -> R.string.appearance_palette_wallpaper
    }

private fun ChatPattern.label(): Int =
    when (this) {
        ChatPattern.None -> R.string.appearance_pattern_none
        ChatPattern.Dots -> R.string.appearance_pattern_dots
        ChatPattern.Stitch -> R.string.appearance_pattern_stitch
        ChatPattern.Waves -> R.string.appearance_pattern_waves
        ChatPattern.Grid -> R.string.appearance_pattern_grid
    }

/**
 * The accent palettes as swatches, each the accent it would draw in the mode now showing. Wallpaper's swatch is the
 * wallpaper's own primary, so it shows what Material You would pick. One radio group: a screen reader hears each
 * swatch's name and whether it is the one chosen.
 */
@Composable
private fun PaletteRow(
    selected: ColorPalette,
    onSelect: (ColorPalette) -> Unit,
    showWallpaper: Boolean,
    modifier: Modifier = Modifier,
) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val palettes = ColorPalette.entries.filter { it != ColorPalette.Wallpaper || showWallpaper }
    Column(modifier = modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(text = stringResource(R.string.appearance_palette_title), style = MaterialTheme.typography.titleMedium)
        Text(
            text = stringResource(R.string.appearance_palette_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Wrapping rather than scrolling sideways, so every choice is in view at any width or font scale.
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            palettes.forEach { palette ->
                val scheme =
                    if (palette == ColorPalette.Wallpaper && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                    } else {
                        staticSchemeFor(palette, dark)
                    }
                LabelledChoice(
                    label = stringResource(palette.label()),
                    selected = palette == selected,
                    onClick = { onSelect(palette) },
                    modifier = Modifier.testTag("appearance_palette_${palette.name}"),
                ) {
                    Box(
                        modifier = Modifier.size(SWATCH).clip(CircleShape).background(scheme.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (palette == selected) {
                            Icon(Icons.Filled.Check, contentDescription = null, tint = scheme.onPrimary)
                        }
                    }
                }
            }
        }
    }
}

/** The chat patterns as small tiles of the chat background, each drawn with its pattern. */
@Composable
private fun PatternRow(
    selected: ChatPattern,
    onSelect: (ChatPattern) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(text = stringResource(R.string.appearance_pattern_title), style = MaterialTheme.typography.titleMedium)
        Text(
            text = stringResource(R.string.appearance_pattern_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Wrapping rather than scrolling sideways, so every choice is in view at any width or font scale.
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChatPattern.entries.forEach { pattern ->
                val isSelected = pattern == selected
                LabelledChoice(
                    label = stringResource(pattern.label()),
                    selected = isSelected,
                    onClick = { onSelect(pattern) },
                    modifier = Modifier.testTag("appearance_pattern_${pattern.name}"),
                ) {
                    val shape = RoundedCornerShape(12.dp)
                    val border =
                        if (isSelected) {
                            BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                        } else {
                            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        }
                    Box(
                        modifier =
                            Modifier
                                .size(TILE)
                                .clip(shape)
                                .background(MaterialTheme.colorScheme.background)
                                .chatPattern(pattern)
                                .border(border, shape),
                    )
                }
            }
        }
    }
}

/** One choice of a swatch-like row: its picture over its name, one radio target. */
@Composable
private fun LabelledChoice(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    picture: @Composable () -> Unit,
) {
    Column(
        modifier =
            modifier
                .width(CHOICE_WIDTH)
                .clip(RoundedCornerShape(8.dp))
                .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
                .semantics { contentDescription = label }
                .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        picture()
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

private val SWATCH = 44.dp
private val TILE = 56.dp

// Wide enough for a name like "Wallpaper" in one line at the default font scale; a longer one wraps to two.
private val CHOICE_WIDTH = 72.dp

@Preview(showBackground = true)
@Composable
fun ThemeModeRowPreview() =
    KnitPreview {
        Column {
            ThemeModeRow(selected = ThemeMode.System, onSelect = {})
            ThemeModeRow(selected = ThemeMode.Dark, onSelect = {})
        }
    }

@Preview(showBackground = true)
@Composable
fun AppearanceScreenPreview() =
    KnitPreview {
        AppearanceScreenContent(
            appearance = Appearance.Default,
            themeMode = ThemeMode.System,
            onBack = {},
            showThemeMode = true,
            showWallpaper = false,
        )
    }

private val CHOSEN = Appearance(ColorPalette.Ocean, pureBlack = true, textSize = ChatTextSize.Larger, pattern = ChatPattern.Stitch)

/** A non-default choice in every row, drawn in it, so each control's selected state and the sample's pattern show. */
@Preview(showBackground = true)
@Composable
fun AppearanceScreenChosenPreview() =
    KnitPreview(appearance = CHOSEN) {
        AppearanceScreenContent(
            appearance = CHOSEN,
            themeMode = ThemeMode.Dark,
            onBack = {},
            showThemeMode = true,
            showWallpaper = false,
        )
    }
