# UI — the shared helpers, and which decision governs them

What every screen is built from: the helpers to reach for before writing one, and the ADRs behind them. A feature's own
screens are routed from its own file: `messages.md` (the chat, the composer, media), `contacts.md`, `calls.md`,
`app-shell.md` (onboarding, theme, avatars), `lora.md`, `spool.md`, `storage.md`.

Each entry names the symbols that trigger it and the ADRs to read (`.agents/memory/decisions.md` maps an id to its
file, amendments included). An entry is an index into its ADRs, not a substitute: where they disagree, the ADR wins
and the entry is fixed. The rules a change must keep are in `.agents/rules/coding.md`, and the defects this plane has
already shipped are the catalogue in `.agents/personas/ui-reviewer.md`. Read both before writing a screen.

## Reach for these first

Paths are under `ui/`.

- **A row of buttons:** `ButtonRow` (`components/`). The buttons share the width, and stack once a label would wrap.
- **Something at the end of a row** (a status, a tag, a button): `AdaptiveRow`. It moves under the title when the two do
  not fit side by side.
- **A few answers, all in view:** `ChoiceButtons`, segments that become radio buttons when a label does not fit. Picture
  choices take `ChoiceGrid`, private to `settings/AppearanceScreen.kt`: equal cells and even rows. Move it to
  `components/` for a second user rather than copying it.
- **A top bar's title:** `BarTitle`. One line, stepping its size down before it ellipsizes.
- **A settings row:** `SettingsSection`, `ToggleRow`, `ChoiceRow`, `NavigatingRow` (`settings/SettingsRows.kt`).
- **Labelled facts:** `DetailCard` and `DetailRow`, under a `SectionHeader`.
- **A person's name:** `PeerNameText`, which keeps the discriminator and the badge. A face: `Avatar`, `GroupAvatar`,
  `RoomAvatar`. A name field: `DisplayNameField`.
- **Loading:** a skeleton on `skeletonPulseAlpha` (`Skeleton.kt`) for a list; `WaitingIndicator` (`chat/`) for an
  attachment, which goes still after 30 s.
- **A long press on something that holds a link or a button:** `longPressOverTaps` (`components/`), around the inner
  thing, which takes the press for itself. Never over a child with an `onLongClick` of its own: both would fire. It
  tells a press a child took (the main pass) from one a list or a guard around it took first (the initial pass).
- **Motion:** `KnitMotion` (`theme/Motion.kt`), never a `tween` or a duration at the call site. ADR 047.
- **An accent drawn as text on a tinted fill:** `readableOn` (`theme/ReadableColor.kt`).
- **Text that reads left to right everywhere** (an id, a key, a log line): `leftToRight()`.
- **A count, or a list of names, in words:** `countText`, `countLabel`, `joinedList` (`util/`).
- **A relative time that keeps up:** `rememberCurrentTimeMillis` and `compactTimeAgo`.
- **A system state read on a settings page:** `rememberOnResume`, read again on every return to the app.
- **A permission:** `MicGate`, `CameraGate`, `LocationGate`, with `PermissionDeniedDialog` for the refusal.
- **A message at the bottom, from a collector that also answers other events:** `snackbarMessages`
  (`SnackbarMessages.kt`), never `showSnackbar` itself. That waits about four seconds for its message to go, and held up
  the share sheet and the new contact's profile behind it (#419). A collector of messages alone may call it directly.
- **A picker, a link or a share sheet:** `launchOrSay` (`Pickers.kt`), `openUrl`, `shareText` (`Links.kt`). Each
  survives a phone with no app for it.
- **A screen drawn black whatever the theme** (the photo editor, the Cover faces review): `LightBarIcons()`
  (`components/`) draws the system bars' icons light while it shows. Without it a light theme's dark icons vanish.
- **A preview:** `KnitPreview`, or `PreviewMedia` where the screen draws pictures (`preview/PreviewSupport.kt`).

## Entries

- **When touching `KnitApp`'s `NavHost`, `popFrom`, `navigateFrom`, `ifOnTop`, `Routes`, any `popBackStack` or any
  `navigate`:** a screen leaving stays drawn and takes taps through its exit transition, and its effects keep collecting
  (GitHub #55). A pop names the entry it means: `popFrom(entry)`, or `ifOnTop(entry) { … }` when there is more to do,
  including for an event the screen answers (saved, removed). The screen a pop leaves the user on must still exist:
  `leaveRemoved` closes every copy of a removed contact's deleted DM (ADR 2026-09.adgd), from the app root
  (`LeaveRemovedContacts`) on `ContactRemovals`, a state the removal sets when its writes are done, since the profile
  that asked may already be gone (#415). It pops by a filled-in route, which matches on an argument only where the
  destination declares it: `Routes.chatArguments`, `Routes.profileDetailsArguments`. detekt's
  `BarePopBackStack` fails any other no-argument `popBackStack()`; one that names its route is safe. A screen opens the
  next one through `navigateFrom(entry, route)` (#416). It takes taps until that one is laid out over it, 20 to 50 ms on
  an emulator, and a second tap in that window stacked one chat twice; later, the tap lands on the new screen. detekt's
  `BareNavigate` fails a `navigate` in a `composable { }` without the check. The app root's own (a share, a notification
  tap, a card, an invite, the HUD) answer no screen and stay bare. A route that takes an argument is never opened with
  `launchSingleTop`, which replays the entry on top with the ViewModel of the old argument. A hit handed back to the
  thread underneath goes through its `savedStateHandle` (ADR 2026-10.4cyt). Open: #59, a root entry's Back. Regression:
  `NavPopFromTest`.
- **When adding a menu, a sheet or a confirmation to the chat (`MessageMenuHost`, `MessageMenu`, `InWindowSheet`,
  `InWindowAlertDialog`):** READ ADR 2026-11.pk9u. A window of its own takes the composer's focus, and the keyboard goes
  with it.
- **When holding a `MediaPlayer` or a `MediaRecorder`:** both wait on the platform's media process with no deadline. A
  player is released through `MediaPlayerTeardown` and prepared with `prepareAsync`; detekt fails `MediaPlayer.release`
  and `prepare` anywhere else. A recorder is driven only by `VoiceRecorder`, on threads of its own (#414), and detekt
  fails its calls elsewhere. `messages.md` has the incident and the recorder's rules.
- **When a screen's content can grow (`FittedFace`, `FaceOverCard` in `call/CallActivity.kt`, `belowTopBar` in
  `chat/ChatScreen.kt`):** the rule is "A screen that does not scroll measures its controls first" in
  `.agents/rules/coding.md`. A new screen is filed in `gen-screenshot-tests.py`'s `WORST_CASE` or `SAFE`
  (`context/testing.md`, "Compose preview screenshot tests").
- **When touching the chat's window of messages (`ChatWindow`, `hasOlder`, `listIndexOf`):** READ ADR 2026-09.hd5n, and
  for the blob sizes ADR 2026-09.fjcw. The list is reversed, index 0 is the newest, and every item emitted before the
  rows shifts them.
- **When a window draws blank, or touching `WindowWedgePolicy` or `MainActivity.watchForUndrawnWindow`:** READ ADR
  2026-09.un9n. The window not drawing and an empty `NavHost` look the same.
- **When touching `AccessibilityInstrumentedTest`, a `contentDescription` or a touch target:** READ ADR 013 and the
  "Accessibility (ATF) suite" section of `context/testing.md`.
