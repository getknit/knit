---
id: "2026-12.xhy9"
slug: sticker-packs-come-from-other-apps-through-a-consented-import
title: "Sticker packs come from other apps through a consented import"
date: 2026-12-02
topics: [attachments, ui, distribution]
---

# ADR 2026-12.xhy9 — Sticker packs come from other apps through a consented import

Status: Accepted (2026-12-02; on in every build from 2.15.0, the 2026-12-23 amendment)

**What was observed.** Knit has stickers (ADR 2026-11.rk6d), but the tray only holds stickers that already came
through a chat, so a new install has an empty tray. The maintainer wanted the Knit Kins, Knit's mascots, as a pack.
Their art is © Knit Kins with all rights reserved, and that rules out Knit's own APK:

- One distribution-key APK serves GitHub, F-Droid, sideload and app-share (`context/distribution.md`). F-Droid accepts
  non-free art only under a licence that allows redistribution (`NonFreeAssets`), and labels an app that promotes a
  non-free app or add-on `NonFreeAdd`.
- Play refuses an app with "limited functionality and content", so one APK per pack will not do; a gallery of packs
  will, and can later sell packs through Play's own billing.

So the art lives in a separate, private gallery app, and Knit takes packs from any app through one documented door.

**What changed.**

- **Behind a build flag, off in a shipped artifact.** `-PstickerPacks` (`BuildConfig.STICKER_PACKS`, read once as
  `STICKER_PACKS_WIRED` in `di/StickerPackWiring`) is on in debug and off in release until the device trials below
  pass. Off, the import activity is not in the manifest (it lives in `src/stickerPacks/AndroidManifest.xml`, added per
  variant), so the action resolves to nothing and no app can reach the door; the import's graph, the tray's pack tabs,
  the Settings row and its route are absent too. The tables are in every build, since the schema never depends on a
  flag: a pack a build with packs stored sits unread in one without. The default lives in source, so F-Droid's
  `-P`-free rebuild resolves it as the release does.
- **The contract** is public, `docs/STICKER_PACKS.md` (`StickerPackContract`): the action `ADD_STICKER_PACK`, started
  for a result; a pack id, version, title and publisher; one `content://` URI per sticker in the `ClipData`, with its
  id and spoken label; a result of `added`, `updated`, `unchanged`, `declined` or `refused` with a reason. Every result
  carries the contract this Knit speaks (`EXTRA_CONTRACT`), and a request written to a higher one is
  `unsupported_contract`, so a later contract can only add. A caller learns whether Knit takes packs at all by
  resolving the action. Knit's code names no app that offers a pack.
- **The caller is whoever Android says started it** (`getCallingPackage`), never a name in the request. A pack is kept
  under `<callerPackage>/<packId>` and pinned to the certificate the caller signs with when it is stored (every signer,
  sorted and joined, for an app with several, which cannot rotate). An update must come from a caller whose rotation
  history (`signingCertificateHistory`, the search `PackageManager.hasSigningCertificate` makes) holds that pin, and
  it moves the pin to the caller's current certificate. So a rotated key keeps its packs, another app cannot replace
  one, and a key the caller rotated away from cannot update a pack after the real app is gone: `signer_changed`.
- **The caller's own files only.** Every sticker URI must be on a content provider the calling package declares, as
  `PackageManager.resolveContentProvider` resolves its authority (`StickerPackImportActivity.ownedBy`); another app's
  provider, `MediaStore` or another user's authority is `bad_request`. Knit holds no media permission today, but a
  caller must never be able to make Knit read a URI with Knit's grants, or learn from `unreadable` whether one exists.
- **Consent before decoding.** `StickerPackImportActivity` checks only the request's shape before its dialog: the
  extras, their bounds, and every URI through `OutsideUris` (content only, never Knit's own provider) and the owner
  check. The title,
  publisher and labels go through `TextLimits.cleanReceived`; one past its bound refuses rather than being cut. The
  dialog names the caller from `PackageManager` (its label cleaned the same way) and shows the pack's words as the
  pack's own. It is drawn in the activity's own translucent window, whose `filterTouchesWhenObscured` covers the Add
  button, and Add arms only after the card has been shown in a focused window for `ARM_DELAY_MS` (500 ms): the caller
  is the foreground app and could otherwise start the import just before a tap it has the person making anyway. The
  armed state is remembered under the focus, so the composition that sees focus go disarms Add, not a frame later. A pack
  Knit holds at the same or a later version answers `unchanged` with no dialog and no toast, since that title is the
  caller's word alone. A bundle that throws as it unparcels is `bad_request`, never a crash of the mesh's process: the
  request is read once, first, and its extras dropped (`replaceExtras(null)`), because the framework's own `finish()`
  asks the intent for autofill's restore token, which unparcels the whole bundle again outside any catch (measured
  on API 29; API 30–32 read the same way in the framework source).
- **A provider cannot hold the import up.** Each sticker is read detached and awaited for at most 10 s
  (`ContentStickerReader`, `READ_TIMEOUT_MS`), all of them for at most 60 s (`IMPORT_DEADLINE_MS`), and a read that
  fails or runs out is `unreadable` with its index, apart from `invalid_sticker` for bytes that are not a sticker. Back
  while the stickers are read stops the import, keeps nothing and answers `declined`.
- **Each sticker is kept as the bytes a send would make of it.** `AttachmentStore.door` is the ingest's door, split
  out; `stickerBytes` runs it with nothing stored, screened or fitted, and keeps the result only when it is a sticker
  (`StickerShape.isSticker`) of at most 256 KiB. A clean lossy WebP and a stripped animation come out as they went in;
  anything the door re-encodes comes out as Knit's own WebP, which it never re-encodes twice. So every send of a pack
  sticker passes the ingest unchanged and reuses the identity the first made (ADR 2026-10.mptm). One sticker that
  fails refuses the whole pack (`StickerPackImporter`), so Knit keeps what the caller showed or nothing.
- **Storage** is two tables, `sticker_packs` and `sticker_pack_items` (DB v44), each sticker's bytes in its row,
  carried in a backup. `StickerPackStore.replace` reads the held row, runs the importer's check on it and writes in one
  transaction, so two consented imports of one pack that race each other cannot both pass and leave the lower version;
  an update keeps the pack's `addedAt`. Never `blobs`: a blob is served to any peer that asks by hash, so a pack kept there would
  answer whether this phone holds it, and the blob sweeps would count it. At most 50 packs and 32 MiB.
- **The tray** shows Saved, Recent, then a tab per pack named by its title, scrolling once there are packs; it opens on
  the first pack when Saved and Recent are empty. A pack cell only sends. Pictures load through `PackStickerImage`
  from the rows; the loader still takes no URI. Settings › Chats › Sticker packs lists the packs and removes one after
  a confirmation; stickers already sent stay in their chats.
- **A pack sticker is sent as its bytes** through `sendStickerBytes`, shared with the tray's saved stickers: no wire
  change, and every build and iOS reads it as the sticker its bytes say it is.
- **No art in this repository.** The debug build's test pack is four shapes Knit draws itself
  (`scripts/gen-sticker-fixture.py`); the debug bridge's `STICKER op import` runs the import on it.

**The alternatives.**

- **The Knit Kins bundled in Knit's APK**, which this ADR first recorded before anything landed: it needs a licence
  F-Droid accepts, or a Play-only bundle that leaves every other install without it.
- **A pack APK Knit reads with `createPackageContext`**: Knit's code would name the pack's package and certificates,
  which is promotion of a non-free add-on, and one APK per pack fails Play's functionality rule.
- **A WhatsApp-style provider Knit queries**: Knit would need a `<queries>` entry per publisher and would read a
  provider whose packs nobody consented to.
- **A zip archive per pack**: one more parser at a trust boundary, with path and size attacks of its own.
- **Pack bytes in `blobs`**: the confirmation oracle above.
- **Pinning the caller's original certificate**, the first in its rotation history, as this ADR first did: a key the
  caller retired, if it leaked, could still update its packs once the real app was uninstalled.
- **A `<meta-data>` contract number on the activity** for callers to read before asking: resolving the action already
  says whether Knit takes packs, and every result says which contract it speaks.

**What it costs.**

- A pack sticker costs the mesh its bytes like any sticker. Over LoRa a receiver sees only its ThumbHash until a faster
  plane brings it.
- An import decodes another app's pictures in Knit's process, after consent: the share target's exposure, with tighter
  bounds.
- A pack's update can change a sticker's bytes under the same id; the tray's memory cache shows the old picture until
  the process ends. A send always reads the rows.
- A gallery cannot ask which packs Knit holds; it remembers what it added. Roadmap.

The tests that keep this true: `StickerPackContractTest`, `StickerPackImporterTest`, `StickerPackRepositoryTest`,
`ContentStickerReaderTest`, `StickerPackImportTest`, `StickerPackImportViewModelTest`, `AttachmentStoreIngestTest`'s
door cases, `KnitDatabaseMigrationTest`'s 41→42, `ChatViewModelTest`'s and `ChatScreenContentTest`'s pack cases, and
`KoinGraphVerifyTest` with `stickerPackModule`.

The device trials ran on emulators on 2026-12-03, with a test caller beside Knit
(`/media/walter/data/knit-trials/2026-12-03-sticker-import/RESULTS.md`):

- a URI on another app's open provider: `bad_request` before any card, with no read logged by that provider;
- a provider whose stream never ends: `unreadable` 10 s after the stalled open, and Back while adding answers
  `declined` with nothing kept;
- taps at Add from the moment the card takes focus: none lands until about 650 ms, past the 500 ms arming;
- a key rotation through APK Signature Scheme v3 (K0 → K1): the rotated app updates and moves the pin, and an app
  signed with K0 alone is then `signer_changed`;
- on API 29, a request whose extras hold a class Knit lacks: `bad_request`, with Knit's process alive. Before the
  extras were dropped, this crashed the process at `finish()`;
- a build with `-PstickerPacks=false`: the action resolves to nothing;
- a pack sticker sent between two emulators through a local relay: received as a sticker with the source file's
  hash, and resent under the first send's identity.

Owed before the flag is on in a shipped artifact: the same send between two lab phones over the radios.

## Amendment 2026-12-23: the import ships in 2.15.0

2.15.0-alpha.1 and 2.15.0 carried the import through `gradle.properties`, at the maintainer's call; the send between two
lab phones owed above is not recorded here. The maintainer asked for it on for good, so `stickerPacks` now defaults to
true in every build type in `app/build.gradle.kts`, where F-Droid's -P-free rebuild reads it. A release's manifest
therefore carries the exported import activity (`src/stickerPacks/AndroidManifest.xml`), as 2.15.0's did; the slim
APK keeps it too. `-PstickerPacks=false` still leaves the activity out.
