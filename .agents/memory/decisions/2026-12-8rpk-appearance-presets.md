---
id: "2026-12.8rpk"
slug: appearance-presets
title: "Appearance presets: accent palettes, pure black, chat text size and patterns"
date: 2026-12-13
topics: [ui, theme, settings]
---

# ADR 2026-12.8rpk — Appearance presets: accent palettes, pure black, chat text size and patterns

Status: Accepted (2026-12-13; `ui/theme/Appearance.kt`, `PresetSchemes.kt`, `KnitTheme`, `ThemePreferences`,
`SettingsStore.appearance`, `ui/settings/AppearanceScreen.kt`, `ui/chat/ChatPatternBackground.kt`,
`scripts/gen-color-scheme.py --presets`). Amends ADR 2026-09.m9h8: its Material You switch becomes one choice of
the palette. Its pins (the positive green, the fixed error red, the avatar slot) stand.

GitHub #17 asked for personalization: chat backgrounds, bubble colours, app icons and animated emoji. This
decision covers the preset part only: a few fixed choices, all on this phone, with no wire, custody or crypto
effect. Alternate icons, animated emoji and backgrounds from the user's own photos are out of scope here.

## One palette choice, and the bubble follows it

Settings › Appearance › Accent color offers Coral (the brand and the default), four generated palettes (Ocean,
Teal, Violet, Amber) and, on API 31+, Wallpaper. The user's own bubble is `primaryContainer`, so it follows the
accent. *Rejected:* a separate bubble colour. Each pairing of bubble, palette and mode would need its own
contrast check, and one coherent scheme per choice answers most of the ask.

Wallpaper replaced the old switch rather than sitting beside it, because two controls that both pick the
scheme can contradict each other. The stored `dynamic_color` key is read only while `color_palette` is absent
(`ColorPalette.of(stored, legacyDynamic)`), so existing installs and restored older backups keep their
colours. `setColorPalette` removes the old key. On API 29–30 Wallpaper draws Coral (`ColorPalette.drawn()`),
which covers a backup restored from a newer phone.

## Generated from one seed, never hand-picked

Each preset is a full light and dark scheme made by `scripts/gen-color-scheme.py --presets` into
`PresetSchemes.kt`, which nobody edits by hand. It uses Material's tonal-spot roles with a livelier primary
(chroma 48 against tonal spot's 36; Coral sits near 66): neutrals at the seed's hue, so the incoming bubble
and every container lean toward the accent. `tertiary` (the positive green) and `error` are referenced by name
and never generated, for m9h8's reasons. Under any palette but Coral the avatar tints are harmonized toward
the primary, the path Material You already used, and the shade does the same (`NotificationAvatars`). A
preset's word in the shortcut fingerprint is its name, while Coral keeps `static`, so no shortcut repaints on
the update. *Rejected:* `material-color-utilities` at runtime, which m9h8 already turned down (a dependency on
the locked set and the F-Droid path), and colours picked by eye, which nothing would check.

Teal's seed moved from #00838F to #007A99 when the first one landed 28° from the positive green.

## Pure black, text size and pattern

- **Pure black** applies only while the theme is dark, under any palette. Background, surface and the lowest
  container go to #000000. The containers above step through near-blacks, so sheets and menus still stand
  off the page. The incoming bubble keeps its tint.
- **Text size** (Small, Default, Large, Larger: 0.875 to 1.3) scales only the message body in `MessageBubble`,
  enlarged emoji with it. Names, times, quotes and the composer keep their size, and the system font scale
  still applies on top.
- **Chat patterns** (Dots, Stitches, Waves, Grid) are tiles drawn in code, rendered once and repeated by a
  shader. They are tinted `onSurface` at 6 % (light) or 8 % (dark), so they follow every palette and mode, and
  never move. They are drawn under the thread's loading, empty and loaded states alike, so nothing pops in.

All four values reach the theme in one `Appearance`, warmed `Eagerly` by `ThemePreferences` like the old flag
was (the issue #2 launch pop). `KnitTheme` provides the chat half as `LocalChatAppearance`, so no screen
threads it through.

## What it costs, and the traps

- **The launch window stays Coral.** `@color/splash_background` is resolved before the process starts, so a
  non-Coral palette or pure black shows the brand's background for the first frame. This is the same small
  mismatch Material You always had. `SplashThemeTest` keeps pinning the Coral default.
- **The pattern is a legibility bound.** Text drawn straight on the chat background must clear 4.5:1 over the
  pattern's darkest pixel. `ChatPatternTest` checks that for every static palette in light, dark and pure
  black, so raise an alpha only with it. The bound is the chat's (`PatternStrength.Chat`). The picker's tiles
  draw each pattern much stronger, at a smaller repeat (`PatternStrength.Picker`), because nothing is read over
  them and at the chat's strength they looked blank.
- **A new preset** is a row in the script's `PRESETS`, then a re-run. `AppearanceTest` fails one whose primary
  sits within 30° of the positive green, or whose text roles drop under 4.5:1 on their containers.
- Lint cannot see that `drawn()` already rules out Wallpaper below API 31, so each `dynamic*ColorScheme` call
  repeats the `SDK_INT` check where `NewApi` can read it.
