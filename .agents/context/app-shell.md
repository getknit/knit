# App shell and shared surfaces — which decision governs which symbol

The symbol → ADR routing for the screens and surfaces around the mesh: onboarding and permissions, device
supervision, About and licenses, Your mesh, the theme and Appearance, avatars and conversation shortcuts.

Each entry names the symbols that trigger it and the ADRs to read (`.agents/memory/decisions.md` maps an id to its
file, amendments included). An entry is an index into its ADRs, not a substitute: where they disagree, the ADR wins
and the entry is fixed. `grep` this file for every symbol you touch; `AGENTS.md` routes here instead of carrying these
lines.

## Entries

- **When touching `legal/`, `ui/about/`, `app/src/main/assets/legal/`, `THIRD-PARTY-NOTICES.md`, or a shipped
  dependency:** READ ADR 2026-09.6eb6. The in-app Open-source licenses list is `legal/ThirdPartyNotices.kt`,
  pinned to the notices table by `ThirdPartyNoticesSyncTest` and to `app/gradle.lockfile`'s
  `releaseRuntimeClasspath` by `ReleaseClasspathNoticesTest` — a new shipped dependency is a row in both files
  (with the artifact prefixes that claim it) or a `NOT_SHIPPED` entry with its reason, and nothing else makes
  those tests pass. A native library's bundled code and data are coordinate-less rows under the row that claims it,
  kept to what its `.so` files show (the WebRTC, translation and Moonshine rows; ADR 2026-10.swvp's 2026-10-22
  amendment). `Packaging.LIVE_CALLS`, `Packaging.TRANSLATE` and `Packaging.STT` rows are on the default release runtime
  and show in the app only where `LIVE_CALLS_WIRED` / `TRANSLATE_WIRED` / `STT_WIRED` (`ThirdPartyNotices.shipped`), so
  the slim APK lists none of them. The license texts are committed copies
  (no Gradle task; `assets/legal/COPYING` is
  byte-pinned to root `COPYING`), and nothing from the build machine — git SHA, timestamp — goes into a
  release's About: the release APK is byte-reproduced by F-Droid, so only the debug variant fills
  `BuildConfig.GIT_SHA`. No license plugin; `legal/InstallSource.kt` is the app's one installer read.
- **When touching `ui/onboarding/`, `ui/Permissions.kt`, `ui/BackgroundBattery.kt`, or `BootReceiver`'s start
  decision:** READ ADR 2026-09.nzpr. Entry is gated on `hasRadioPermissions` alone — the transports assume
  those grants (`@SuppressLint("MissingPermission")` is a lint suppression, not a runtime guard), so the mesh
  never starts without them. `POST_NOTIFICATIONS` and the battery exemption are optional rows on the
  permissions page (`MessageNotifier` self-checks before posting), and `SettingsStore.onboardingSeen` only
  picks which page a returning phone opens on, never whether onboarding shows. The name page writes through
  the shared `ui/components/DisplayNameField`; a grant added to `requiredRadioPermissions` re-wedges the
  front door.
  The battery row (here and in Settings) reads `ui/BackgroundBattery.kt`'s three-position enum, not the bare
  exemption — READ ADR 2026-09.gc3m before touching it: Restricted wins over a stale exemption, and no prompt
  of ours can lift it, so that state always lands on "Open settings".
  The unused-app row beside it reads `ui/UnusedAppPause.kt` (`isAutoRevokeWhitelisted`, API 30+, null below
  so the row hides) — READ ADR 2026-09.54xg: it has no prompt, its default is not an error (`quietHint`), and
  its callback is `openUnusedAppPauseSettings`, not `openSettings`, because Android 11 keeps the switch on a
  page of its own.
- **When touching `data/settings/Preset` / `PresetSetting` / `orPreset`, `PresetStore` (`apply`, `customised`),
  `SettingsKeys.SETTINGS_PRESET`, onboarding's `OnboardingStep.PRESET` / `PresetPage` / `OnboardingViewModel.returning`,
  `ui/preset/` (`PresetChoices`, `presetLines`, `StartingPointScreen`), or a covered getter
  (`linkPreviewsEnabled`, `typingIndicatorsEnabled`, `readReceiptsEnabled`, `translationEnabled`, `secureScreens`,
  `coverFacesEnabled`, `bluetoothDownloadLimit`, `TranscriptStore.enabled`, `AwareSwitch.readOn`):** READ ADR
  2026-11.j8pf. The picked preset is stored and each covered getter falls back to it (`orPreset`); a person's own value
  outranks it. An absent preset reads `STANDARD`, the pre-preset literals. Relays are never a folded default: a
  relays-on preset writes the consent and the switch in one edit, on a reset only, with `RelayConsentText` on screen.
  Onboarding writes the pick on leaving PRESET (before NAME marks the intro seen), and a returning or restored phone
  never reaches the page. A new covered switch needs its `PresetSetting`, its `orPreset` getter, a value per preset and
  a `presetLines` line. Regression: `PresetStoreTest`, `OnboardingViewModelTest`.
- **When touching `ui/DeviceSupervision.kt`, `ui/components/PermissionDeniedDialog`, the `settingsHint` of a
  permission row, or the location / mic / camera gates' denial copy:** READ ADR 2026-09.a8ud. A parent's or
  an administrator's denial (`POLICY_FIXED`) is indistinguishable from "don't ask again" from inside the
  app, so the only signal is *who administers the phone* — Family Link by its pinned profile-owner package,
  else any management signal — and every hint is conditional ("if Settings greys it out as Disabled by
  admin", the platform's own wording). Family Link
  can hold only the classic groups (never Nearby devices), so `supervisedHint` names a parent on the radio
  row only where Location is in it; a managed phone is named everywhere. Family Link's pauses and downtime
  leave the running foreground service alone (device-verified 2026-09-16) — don't add restart machinery
  for them; `android.app.admin.*` / `UserManager` stay confined to that one file (detekt).
- **When touching `ui/yourmesh/`, `mesh/ContributionLedger`, `data/settings/ContributionJournal`,
  `data/peer/MetPeer*`, `ForwardDao.observeCarriedForOthers`, or the `onRelayed` / `onServed` hooks in
  `MeshRouter` / `ForwardSync`:** READ ADR 2026-09.2v2t. The Your mesh screen's numbers are shown to the user
  as things their phone *did*, so a credit happens only at a hand-off (this phone sent someone else's chat
  frame to ≥ 1 peer), once per frame, never for our own frames or a DM addressed to us; "handed straight to"
  is a live-link send and is never worded "delivered". "Nearby" and "met" both derive from
  `MeshController.neighbors` (ADR 2026-09.2ajk) — don't add a second gate. Counters flush on the 60 s tick,
  never per frame, and nothing here leaves the phone.
- **When touching the theme or Settings › Appearance: `ui/theme/Theme.kt` (`KnitTheme`, `LightColorScheme`,
  `DarkColorScheme`), `ui/theme/Appearance.kt` (`Appearance`, `ColorPalette`, `ChatTextSize`, `ChatPattern`,
  `LocalChatAppearance`, `staticSchemeFor`, `pureBlack`, `drawn`, `scaledBy`), `ui/theme/PresetSchemes.kt`,
  `ThemePreferences`, `KnitSemanticColors`, `DynamicColor.kt`, `ThemeMode`, `SettingsStore.appearance` /
  `themeMode` and their keys (`color_palette`, `pure_black`, `chat_text_size`, `chat_pattern`, the legacy
  `dynamic_color`, `theme_mode`), `ui/settings/AppearanceScreen.kt` / `AppearanceViewModel`,
  `ui/chat/ChatPatternBackground.kt` (`chatPattern`, `PatternStrength`), or `scripts/gen-color-scheme.py`:** READ ADR
  2026-12.8rpk, ADR 2026-09.m9h8 and ADR 2026-09.v5ck. One `Appearance` value, warmed `Eagerly` by
  `ThemePreferences` so the first frame draws the chosen palette (issue #2); light or dark alone is the platform's
  per-app night mode and is never read at composition. The positive green, `error` and the avatar slot are pinned in
  every palette; a preset is generated by the script into `PresetSchemes.kt`, never edited by hand, and its primary
  stays 30° from the green (`AppearanceTest`). Wallpaper below API 31 draws Coral (`drawn()`), and every
  `dynamic*ColorScheme` call repeats the `SDK_INT` check for lint. The chat pattern's alpha (`PatternStrength.Chat`) is
  bounded by `ChatPatternTest` (4.5:1 for text over its darkest pixel); the picker's tiles draw it far stronger
  (`PatternStrength.Picker`, at least 2:1 against their background), and the text size scales the message body only. The
  launch window stays Coral (`SplashThemeTest`). Regression: `AppearanceTest`, `ColorSchemeTest`,
  `ThemePreferencesTest`, `ChatPatternTest`, `AppearanceScreenContentTest`, `AppearanceViewModelTest`, the appearance
  cases of `SettingsStoreTest`.
- **When touching `ui/components/Avatar`, `ui/components/GroupAvatar`, `ui/theme/AvatarTint.kt`,
  `data/message/GroupFaces.kt`, `ui/util/ClusterGeometry.kt`, or the notification avatars in
  `notifications/NotificationAvatars`:** READ ADR 2026-09.j8c7. A photo-less avatar's colour is keyed on the
  **node id** (`avatarTintIndex`, pinned by `ColorSchemeTest`), from a static twelve-hue palette that
  `scripts/gen-avatar-palette.py` generates; under Material You `KnitTheme` harmonizes it toward the
  wallpaper's primary (a 15°-capped Oklch hue turn, tone kept), and the shade draws the same slot the same
  way. Pass a name as the key only for a face with no identity behind it. A photo-less **group** is a
  cluster of its other members (`groupFaceIds`: self out, by node id, at most four, at least two — else a
  people glyph on a disc tinted by the group id) laid out by `clusterCells`, which the shade draws from the
  same cells; renderers never re-sort — READ ADR 2026-09.zapp.
- **When touching `notifications/ConversationShortcuts`, `ConversationShortcutSync`, `ConversationFaces`,
  `ui/OfferedConversations`, `Notifier.retainConversations`, the `ConversationGate` checks in `KnitApp` /
  `NotificationActionReceiver`, or anything that publishes, removes or opens a conversation shortcut:** READ
  ADR 2026-10.jbsa. The launcher's conversation shortcuts are derived from the chat list's universe
  (`visibleConversations`), never hooked per removal path: a pass removes a gone thread's live copy, disables
  a pinned one, enables one that came back and refreshes a changed face by the fingerprint in its extras — and
  never creates one (only a notification's push does; a push stamped after the pass read its inputs wins). The
  messages table is read inside a pass, never watched, and the peer and group tables only for the shortcuts'
  own rows (`ShortcutWatch`, `IN (:ids)`) — never `observeDirectory`, which every profile frame re-runs. A
  route or an inline Reply under a thread the list no longer offers opens the chat list or sends nothing.
  Robolectric's shortcut shadow drops `removeLongLivedShortcuts`: test on `FakeShortcutStore`. Regression:
  `ConversationShortcutSyncTest`, `ConversationShortcutsPlanTest`.
