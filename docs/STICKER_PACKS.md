# Offering Knit a sticker pack

Any Android app can offer Knit a sticker pack. Knit shows the person a dialog naming your app and the pack; if they tap
Add, Knit reads the stickers, checks each one, and keeps its own copy. The pack then has a tab in Knit's sticker tray,
and the person can remove it in Settings › Chats › Sticker packs. Knit names no sticker app in its own code: this page
is the whole contract (ADR 2026-12.xhy9).

This is contract version **1**. "Must" below is a rule Knit enforces: a request that breaks one is refused.

## Whether this Knit takes packs

Not every Knit build offers the import: it is in development builds and off in released ones until it ships. A Knit
without it has no activity for the action, so ask Android before offering a pack. Declare the action in your manifest's
`<queries>`:

```xml
<queries>
    <intent>
        <action android:name="app.getknit.knit.action.ADD_STICKER_PACK" />
    </intent>
</queries>
```

Then resolve it:

```kotlin
val offer = Intent("app.getknit.knit.action.ADD_STICKER_PACK").setPackage("app.getknit.knit")
val knitTakesPacks = packageManager.resolveActivity(offer, 0) != null
```

When it resolves to nothing, Knit is not installed or this Knit takes no packs: say so rather than starting it.

## The request

Start Knit's activity **for a result** (`registerForActivityResult(StartActivityForResult())`, or
`startActivityForResult`). Knit identifies your app by the calling package Android reports, never by anything in the
request, and refuses a request that did not ask for a result.

```kotlin
val intent =
    Intent("app.getknit.knit.action.ADD_STICKER_PACK")
        .setPackage("app.getknit.knit")
        .putExtra("app.getknit.knit.extra.CONTRACT", 1)
        .putExtra("app.getknit.knit.extra.PACK_ID", "garden")
        .putExtra("app.getknit.knit.extra.PACK_VERSION", 3)
        .putExtra("app.getknit.knit.extra.PACK_TITLE", "Garden friends")
        .putExtra("app.getknit.knit.extra.PACK_PUBLISHER", "Example Studio")
        .putExtra("app.getknit.knit.extra.STICKER_IDS", arrayOf("circle", "star"))
        .putExtra("app.getknit.knit.extra.STICKER_LABELS", arrayOf("Coral circle", "Violet star"))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
intent.clipData = ClipData.newUri(contentResolver, "stickers", circleUri).apply { addItem(ClipData.Item(starUri)) }
launcher.launch(intent)
```

| Extra (`app.getknit.knit.extra.`…) | Type | Must be |
| --- | --- | --- |
| `CONTRACT` | int | the contract the request is written to: `1` |
| `PACK_ID` | String | `[a-z0-9._-]{1,64}`, unique within your app |
| `PACK_VERSION` | int | 1 or more; a higher number updates a pack Knit holds |
| `PACK_TITLE` | String | 48 characters at most, one line, in the person's language |
| `PACK_PUBLISHER` | String | 48 characters at most |
| `STICKER_IDS` | String[] | one per sticker, `[a-z0-9._-]{1,64}`, unique within the pack |
| `STICKER_LABELS` | String[] | one per sticker, 64 characters at most: what TalkBack reads |

The stickers ride the `ClipData`: one URI per sticker, in display order, 1 to 120 of them, granted with
`FLAG_GRANT_READ_URI_PERMISSION`. `STICKER_IDS` and `STICKER_LABELS` run parallel to the items. Each URI must be:

- a `content://` URI (Knit reads no `file://` URI);
- on a content provider **your own package declares**, as Android resolves its authority. A `FileProvider` of your app
  is fine; another app's provider, `MediaStore` or a URI on behalf of another user is refused, even with a grant;
- readable with the grant you give. Knit reads each one once, after the person taps Add, and never asks for a
  persistable grant.

Serve the files from local storage. Knit gives each sticker's read 10 seconds and the whole pack 60 seconds, and stops
reading after that.

Words over their bound are refused, not cut. Control and direction-override characters are removed.

## The stickers

Knit keeps each sticker as the bytes it would send for it, and only if those bytes are a sticker: a WebP with
transparency, no larger than 640 px on its long side, at most 256 KiB. A transparent PNG is accepted and kept as Knit's
own WebP. An opaque picture is not a sticker.

For the best result, ship what Knit keeps unchanged: a **lossy** WebP with an alpha channel (`VP8X` + `ALPH` + `VP8 `
chunks, no EXIF, XMP or ICC), 512 px square, within about 32 KiB. Every phone then sends the very same bytes, and a
sticker crosses Bluetooth in seconds.

One sticker that fails refuses the whole pack: Knit keeps exactly what your app showed, or nothing.

## What Knit does with a request

1. Checks the request's shape: the extras, their bounds, and every URI against the rules above. Nothing is read yet.
2. Looks at the pack it holds under your app and this pack id, if any. A pack it holds at this version or a later one
   answers `unchanged` with no dialog; one it holds from your app signed otherwise answers `signer_changed`.
3. Shows the dialog: your app's name and icon as Android reports them, then the title, publisher and count as the
   pack's own words. Add takes no tap for half a second after the dialog appears, or while another window covers it.
4. On Add, reads every sticker and checks it. Back stops the reads and keeps nothing.
5. Keeps the pack in one step, after checking again what it holds under the key, so two requests racing each other
   cannot leave the lower version.

## The result

Every result Knit hands back carries `app.getknit.knit.extra.CONTRACT`: the highest contract this Knit speaks.

| Result code | `app.getknit.knit.extra.RESULT` | Meaning |
| --- | --- | --- |
| `RESULT_OK` | `added` | The pack is new to Knit. |
| `RESULT_OK` | `updated` | Knit held an earlier version and replaced it. |
| `RESULT_OK` | `unchanged` | Knit already holds this version or a later one; no dialog was shown. |
| `RESULT_CANCELED` | `declined` | The person said no, or backed out while the stickers were read. |
| `RESULT_CANCELED` | `refused` | See `app.getknit.knit.extra.REASON`. |

A `RESULT_CANCELED` with no extras means the person left before Knit answered.

| `REASON` | Meaning |
| --- | --- |
| `not_ready` | Knit's storage is not open. Ask the person to open Knit first. |
| `no_caller` | The request was not started for a result, or Android would not name your app. |
| `bad_request` | An extra is missing, of the wrong type or past its bound, or a URI breaks a rule above. |
| `unsupported_contract` | `CONTRACT` is above the one this Knit speaks (the result's `CONTRACT`). Ask with that one. |
| `too_many` | More than 120 stickers. |
| `too_large` | A sticker past 256 KiB; `app.getknit.knit.extra.INDEX` names it, counted from 0. |
| `unreadable` | A sticker would not read: no grant, a provider that threw, or past the time bounds; `INDEX` names it. |
| `invalid_sticker` | A sticker that read but is not a sticker; `INDEX` names it. |
| `signer_changed` | Knit holds this pack from your app under a certificate your app no longer proves. The person must remove it first. |
| `storage_full` | Knit holds 50 packs or 32 MiB of them already. |

## Whose pack it is

Knit keeps a pack under your package name and your pack id. Two apps may use the same pack id; neither can replace the
other's pack.

A stored pack is pinned to the certificate your app is signed with when it is stored (all of them together, for an
app with several signers). An update must come from your package signed with a certificate whose rotation history
(APK Signature Scheme v3) holds that pin. Rotating your signing key therefore keeps your packs, and each update moves
the pin to your current certificate, so a key you rotated away from cannot update them later. An update signed in any
other way is `signer_changed`.

## Limits

| What | Most |
| --- | --- |
| Stickers in a pack | 120 |
| One sticker, read or kept | 256 KiB |
| One sticker's long side | 640 px |
| Packs Knit keeps, from every app | 50 |
| Bytes of every pack together | 32 MiB |
| One sticker's read | 10 s |
| All of a pack's reads | 60 s |

## Versions of this contract

A later contract only adds to an earlier one: new optional extras, new results or reasons. It never changes what an
extra above means. A request carries the number it was written to; Knit answers any number up to its own and refuses a
higher one with `unsupported_contract`, handing back the number it does speak. Treat a `REASON` you do not know as a
refusal.
