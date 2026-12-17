# Coding standards

Invariants for all Kotlin/Compose/data code. (Mesh-specific invariants are in `rules/mesh.md`.)

## Style & DI

- Match the surrounding Kotlin style: official Kotlin style, 4-space indent, trailing commas.
- **DI is Koin.** Declare singletons/ViewModels in the `di/` modules; resolve ViewModels in Compose with
  `org.koin.androidx.compose.koinViewModel()` and the ViewModel DSL from
  `org.koin.core.module.dsl.viewModel` (**not** the deprecated `androidx.viewmodel.dsl` one). Why Koin and
  not Hilt: `context/toolchain.md`.

## Compose

- **Motion comes from `ui/theme/Motion.kt`.** Reach for `KnitMotion`'s named specs and transitions
  (`spatial`/`effects`, `enterPop`/`enterReveal`, `rememberPressScale`) rather than writing a `tween`, an
  easing or a duration at a call site — they carry the reduce-motion gate with them. ADR 047.
- **Never compose an infinite animation on a screen that has settled.** A live `rememberInfiniteTransition`
  keeps Compose from going idle, so every `awaitTag`/`waitForIdle` on that screen times out — it hangs the
  seeded suite and the Robolectric `*ScreenContentTest`s rather than just looking wrong. Tie it to a
  transient state (typing, loading) as `KnitStitchIndicator` and `ChatListSkeleton` do. Finite animations
  are fine; the test clock advances them.
- **Turning a hard swap into an `AnimatedContent` moves the `contentDescription` to the container.** Both
  children are composed mid-transition, so two labelled children announce twice. ADR 047.
- **Don't bind a Compose `TextField` directly to a DataStore-backed flow.** The async write→emit
  round-trip lags a keystroke and resets the field (you can only type one character). Hold editable text
  in a local `MutableStateFlow` in the ViewModel and persist to DataStore in the background — see
  `ProfileViewModel`.

- **A screen that does not scroll measures its controls first.** A `Column` hands each unweighted child, in order,
  whatever height the ones before it left, so content that grows (a long name, a notice, a translated line, a strip of
  who is in a call) takes the height from the buttons under it, and nothing errors: the walkie call's buttons on
  2.14.0-alpha.0 were squeezed to slivers this way. Put everything between a pinned header and the controls in one
  weighted child (`Modifier.weight(1f)`), and let what is in it shrink by content (`FittedFace`, `FaceOverCard` in
  `ui/call/CallActivity.kt`) or scroll; or let the whole screen scroll with its controls. An unweighted
  `verticalScroll` or `LazyColumn` above a button row has the same flaw: it takes every pixel left. A `Scaffold`'s
  `bottomBar` is measured before its body and is safe while it holds no growable content. The preview layout audit's
  squeezed check catches the shape only where a preview draws the content at its longest, so a screen like this is
  listed in `scripts/gen-screenshot-tests.py`'s `WORST_CASE` with previews that do (`context/testing.md`, "Compose
  preview screenshot tests"). A composable added to a screen gets a preview of the screen with it in the same change.
- **A screen navigates only while it is on top.** A screen on its way out stays drawn, takes taps and keeps collecting
  until its transition ends. From a second tap or a late event, a bare `popBackStack()` closes the screen underneath,
  and one deep that leaves a blank app (GitHub #55); a bare `navigate()` opens the next screen twice, or over wherever
  the user went (#416). Use `popFrom(entry)` and `navigateFrom(entry, route)`, or `ifOnTop(entry) { … }`
  (`ui/KnitApp.kt`). detekt's `BarePopBackStack` and `BareNavigate` fail the rest.
- **Look for the helper before writing one.** Button rows, choice rows, gates, pickers, avatars, loading states and the
  rest are listed in `context/ui.md`; each carries a fix a copy would start without.
- **Text the user reads or hears is a string resource, never a literal.** detekt's `HardcodedUiText` fails one in
  `Text`, a `contentDescription` or a notification; a helper that words something returns a `@StringRes` id or takes
  a `Context`. Positional placeholders, `<plurals>` for counts, no sentence assembled in code.
  `context/translations.md`.

## Data layer

- **Multi-step data-layer mutations must be transactional — the "single writer" was a myth.** The mesh
  serializes *inbound* frames through one `MeshRouter` `inbound.collect`, but the same repos are also
  written off that path — UI actions on `viewModelScope`, `NotificationActionReceiver` on the app mesh
  scope, and session-scope loops (the 10-min custody prune, `watch*`, `heal`) — all on multi-threaded
  dispatchers, so a read-then-write or two-table write **can** interleave. Any such mutation runs in
  **`db.withWriteTransaction { }` at the repository layer** (the `GroupRepository.recordDeparture` idiom;
  there are **no** DAO `@Transaction` methods — keep DAOs thin). It takes the write lock at `BEGIN` (Room 3
  issues `IMMEDIATE`; Room 2's `withTransaction` issued `EXCLUSIVE`), so a second write transaction cannot
  interleave with the first — that closes the check-then-act cases (`ReactionRepository.apply`'s LWW,
  `ForwardRepository`'s count→evict, `GroupRepository.leave/delete`,
  `BlobRepository.deleteIfUnreferenced`) and the UI-`leave`-vs-`InboundPipeline.reconcileGroup`
  group-resurrection race (both sides must be transactional, or the blind roster upsert re-creates a
  just-left group). **Two things a Room transaction can't cover:** (1) in-memory state that must stay in
  lockstep with the committed rows — `ForwardRepository`'s shared `StoreDigest` — also needs a repo-level
  **`Mutex`, held *outer* to `withWriteTransaction`** (inner deadlocks on SQLCipher's single connection),
  with the digest updated **after** commit under that lock; (2) a **DataStore** read (own-avatar hash,
  blocked-ids) can't enroll, so hoist it **before** the transaction. A blob GC racing an *independent*
  inserter is only narrowed, not closed — the content-addressed blob self-heals via a `BlobExchange`
  re-pull. Finding #13 in `docs/ARCHITECTURE_REVIEW.md`.
- **Never call `BitmapFactory` directly — decode through `data/ImageDecode.kt`.** `decodeOrientedBounded`
  (a `Uri` or captured JPEG) and `decodeBoundedFromBytes` (a blob) do the `inJustDecodeBounds` pre-pass,
  refuse a header past `MAX_DECLARED_PIXELS` (`PEER_MAX_DECLARED_PIXELS` for someone else's bytes, since an
  interlaced or progressive picture's decoder holds the whole image whatever the sample), pick an `inSampleSize`
  from the long side (`sampleSizeFor`, #399), and downscale to an exact bound. A bare `BitmapFactory.decode*` trusts the
  image's own pixel dimensions, and for anything off the mesh — a peer's avatar, an attachment — those are
  attacker-chosen: a ~30 kB PNG at 12000² decodes to ~576 MB. detekt's `ForbiddenImport` enforces this on
  our sources and `scripts/dex-bitmap-gate.sh` enforces it on the release dex, libraries included. ADR 051. Coil
  decodes with its own decoders, so its loader reads every header first through `PeerBoundDecoder`
  (`knitImageComponents`, #401), whatever the source: register a new Coil decoder after it.
- **A content resolver refuses a stream by throwing, not by answering null.** `openInputStream` throws
  `FileNotFoundException` for a file Knit may not open and `SecurityException` for a `content://` item it has no
  grant for (revoked, expired, or deleted since the share). Every read of a picked or shared `Uri` catches both and
  fails as unreadable: `decodeOrientedBounded` answers null, `AttachmentStore`'s reads use `runCatching`. One
  uncaught on `viewModelScope` takes the app and the mesh service down with it (#268).

## Threads

- **Nothing on the main thread blocks, touches the network or waits on the media process.** A socket call there throws
  `NetworkOnMainThreadException` in every build, and the JVM tests never see it (d2d51d75c: a direct link's BYE sent
  through Restart mesh). Follow a new `close()` or `stop()` back to every main-thread caller. The mesh's start, stop
  and restart run on `OffMainMeshController`'s worker (ADR 2026-11.tmkt). A `MediaPlayer` is released through
  `ui/media/MediaPlayerTeardown` and prepared with `prepareAsync` (02af0c4e7; detekt's `ForbiddenMethodCall`). Mark a
  function that blocks `@WorkerThread` and a main-thread entry point `@MainThread`, so lint's `ThreadConstraint` can
  check the direct calls between them; it follows neither a coroutine lambda nor an unannotated hop. The full shape is
  shared shape 1 in `rules/shared-shapes.md`.

## Coroutines

- **A launched periodic loop runs its rounds through `everyRound` (`mesh/MeshCoroutines.kt`).** On a
  `SupervisorJob` scope, a throw ends only the coroutine that threw: a bare `while (true) { delay(n); round() }`
  loses every later round for the session, and the only trace is one `MeshScope` warning (#206). `everyRound`
  hands a failed round to its `onFailure` and runs the next on time. A collector or a loop that must act first and
  wait after guards each pass with `runRound` instead. Both treat a `CancellationException` as a failed round while
  the caller is still active, so a leaked timeout cannot end the loop either. detekt's `BarePeriodicLoop` fails the
  bare shape, except the loops in its baseline (#207, `context/toolchain.md`).
