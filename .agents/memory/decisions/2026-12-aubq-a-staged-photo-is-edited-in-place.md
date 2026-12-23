---
id: "2026-12.aubq"
slug: a-staged-photo-is-edited-in-place
title: "A staged photo is edited in place, from its staged bytes"
date: 2026-12-12
topics: [attachments, ui, privacy]
---

# ADR 2026-12.aubq — A staged photo is edited in place, from its staged bytes

Status: Accepted (2026-12-12; behind `BuildConfig.IMAGE_EDITOR`, on in every build from 2.15.0, the 2026-12-23
amendment)

**What was observed.** GitHub #25 asked for a simple image editor when sending a photo: emoji, a marker, a crop, undo and
redo, and a way to keep the edit. People edited in another app first and shared the result in. The maintainer chose the
scope on 2026-12-12: those tools plus a quarter turn, an opaque box and text, a Done that replaces the staged photo, a
separate "Save a copy" to the gallery, and a build flag until a device trial passes.

**What changed.** A still picture staged in the composer, on its own or as an album tile, opens in the editor when its
thumbnail is tapped (`ChatViewModel.editStaged`). The editor decodes the **staged blob's own bytes**, never the picked
source, bounded to `PHOTO_MAX_DIMENSION` by `decodeWholeOriented`. It edits them as an immutable `ImageEdit`: marks
(`Mark.Stroke`, `Mark.Box`, `Mark.Label` for emoji and text) in the photo's pixels, then a crop, then quarter turns.
`EditHistory` keeps every state for undo and redo. Done exports through `EditRender.export` onto a software copy,
encodes with `encodeSentPhoto` (the encoder face redaction uses, at `AttachmentStore`'s qualities, so the pass-through
keeps the bytes), and ingests the result like any photo: room screening and the relay fit included. The result takes the
old photo's slot, the same index in an album, and the old blob goes unless a message holds it. An edit that changed
nothing stages nothing new.

Nothing reaches the wire: an edited photo is a photo, so no peer, custody rule or iOS build needs to know.

The alternatives, and why not:

- **Editing the picked source.** It would show the editor a photo whose faces Cover faces had not yet covered, and every
  door (picker, share sheet, keyboard, camera, album) would need its own gate. Starting from the staged bytes means the
  editor only ever adds marks, crops or turns over what the review left, so no edit or undo can bring a covered face
  back. It costs one more JPEG generation at 1280 px.
- **Blur or pixelate as a tool.** Both can be reversed (ADR 2026-10.whkk). The box is one opaque colour on a copy.
- **Opening the editor on every pick.** The issue asks for an option, and most photos go as they are.

**What it costs.** A second lossy encode of an edited photo. The editor holds one decoded 1280 px bitmap and a history of
at most `EditHistory.MAX_STATES` small edit states; the oldest drop past that. Emoji and text are drawn by the platform
font on the phone that edits, so a glyph its font lacks is drawn missing, on screen and in the photo alike.

**What it does not cover.** GIFs, animated WebP, stickers, link cards, files and videos are not edited. A Wi-Fi Direct
transfer is not edited. Text is one line of at most 80 characters.

**The trap.** Done must not close the editor before the edit is in place. Closed at once, the composer shows the
unedited photo still staged while the edit is ingested, and a quick Send sends what the person boxed out (the security
review's finding, 2026-12-12). So `PhotoEditor.finish` leaves the editor busy until `ChatViewModel.finishEdit` has
swapped the photos and calls `close`, `send` takes nothing while an edit is open, and an edit that cannot be applied
says so (`edit_not_applied`). The screen must draw what will be sent: both go through `EditRender.draw`, and a preview drawn any other way
would let the sent photo differ from the one approved. Every entry point asks `BuildConfig.IMAGE_EDITOR` itself so R8
drops `edit/` and `ui/edit/` from a release with the flag off (checked against the release mapping, 2026-12-12). The
guards: `ImageEditTest`, `EditGeometryTest`, `EditRenderTest` (a box leaves nothing of what it covers, through the
encode), `PhotoEditorTest`, `PhotoEditorScreenContentTest`, and `ChatViewModelTest`'s photo editor block (`theUneditedPhotoCannotBeSentWhileItsEditIsPutInPlace` holds the ingest open).

## Amendment 2026-12-23: the editor ships in 2.15.0

2.15.0-alpha.1 and 2.15.0 carried the editor through `gradle.properties`, at the maintainer's call; no separate device
trial of the editor is recorded here. The maintainer asked for it on for good, so `imageEditor` now defaults to true in
every build type in `app/build.gradle.kts`, where F-Droid's -P-free rebuild reads it, and R8 keeps `edit/` and
`ui/edit/` in a release. The slim APK keeps it, as 2.15.0's did. `-PimageEditor=false` still turns it off.
