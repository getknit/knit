---
id: "2026-12.k5bq"
slug: a-picture-fills-its-bubble-edge-to-edge
title: "A picture fills its bubble edge to edge"
date: 2026-12-04
topics: [ui, attachments]
---

# ADR 2026-12.k5bq — A picture fills its bubble edge to edge

Status: Accepted (2026-12-04)

**What was observed.** A user asked for photos and link-preview pictures without a frame, as WhatsApp has drawn them
since its 2026 redesign (Android beta in March, iOS in July). Every child of a bubble sat inside one 12/8 dp padded
column, and a photo and a video clipped themselves to 12 dp corners inside it, so each picture had a band of bubble
colour round it. A link card was a 220 dp `surface` card inside the same padding. The time and ticks always took a
line of their own under the picture, so a photo with no caption still had a footer strip.

**What changed.** UI only: no wire, no database, no flag.

- **One fixed-width slot** (`MEDIA_WIDTH`, 220 dp, `mediaSlot`). A picture's height follows its ratio, clamped to
  120–260 dp (300 dp for a video, as ADR 2026-10.hmfe capped it), and the picture is cropped into it
  (`ContentScale.Crop`). A tap still opens the whole picture. The flagged, failed and arriving boxes and the ThumbHash
  placeholder (ADR 2026-11.sv25) take the same width, so nothing jumps when the bytes land. The alternative, today's
  fit-and-narrow, kept every pixel but gave a tall photo a narrow bubble, and a caption wider than the picture then
  left a gap beside it.
- **Edge to edge.** `bubbleArmOf` is the bubble's one dispatch of which arm draws the attachment; `bubbleMediaLayout`
  reads it. A photo, a video or a decoded link card runs past the side padding (`Modifier.bleedHorizontal`) and the
  bubble's own shape clips it. It meets the top edge only with no name, heard-author line or quote above it, and the
  bottom only with no body, location or not-relayed marker below it. A bubble with flush media is capped at
  `MEDIA_WIDTH`, so a caption, name or quote wraps inside it.
- **The time rides on a picture with nothing below it** (`BubbleMeta`, `BubbleMetaStyle.OnMedia`): white in a black
  60% pill at the bottom end, like the video's duration badge, with the read tick in coral 80 lightened as far as 3:1
  needs against the pill over white (`onMediaReadTint`). White text on the pill over white is 5.7:1.
- **A link card's picture is flush across the top**, its title, description and host on a full-width band of the
  bubble's fill lifted halfway to `surface` (`LINK_BAND_LIFT`), their colours darkened by `readableOn` as far as the
  band needs. Its link is in the body, so it never meets the bottom edge.

**Amendment (2026-12-09): an animated picture is drawn whole.** A keyboard's GIF (Gboard's, 220 × 334) lost half of
"HAPPY" and "BIRTHDAY!" to the crop: a GIF's words sit at its top and bottom edges, and a photo's rarely do. An animated
picture (`ChatRow.attachmentAnimated`) takes `animatedSlot`: the same width, its ratio over a wider clamp
(`ANIMATED_MIN_HEIGHT` 80 dp to `ANIMATED_MAX_HEIGHT` 360 dp), and `ContentScale.Fit`, so a shape past even that clamp
is letterboxed in the bubble's fill, never cut. A photo keeps the crop. A receiver learns a picture is animated only
when its bytes land, so its ThumbHash placeholder takes a photo's slot and a tall GIF grows once as it decodes; a
sender's placeholder takes the animated slot from the start.

**Amendment (2026-12-11): every picture is drawn whole, and a tall one narrows its bubble.** A portrait phone
screenshot (1080 × 2424) sent to a contact lost its status bar and its bottom to the crop: a screenshot's words, like a
GIF's, run to its edges, and a cropped one can drop the very line it was sent to show. Every picture now takes
`pictureSlot` and `ContentScale.Fit`, which replace `mediaSlot` and `animatedSlot` for pictures: `MEDIA_WIDTH` wide while
that leaves it no taller than `PICTURE_MAX_HEIGHT` (360 dp), else narrowed to keep that height, never below
`PICTURE_MIN_WIDTH` (120 dp), its height between `PICTURE_MIN_HEIGHT` (80 dp) and the cap. A shape past those floors is
letterboxed in the bubble's fill. The bubble's width cap follows the slot (`MessageBubble`'s `pictureRatio`, seeded from
the ratio cache or the ThumbHash and set again by the decode), so a caption wraps to a narrowed picture as it does to a
full-width one, and the flagged, failed and arriving boxes take the same width. This brings back the narrow bubble the
first decision turned down, but without its gap: that gap came from a bubble wider than its picture, and the cap now
keeps them equal. Being animated no longer changes a picture's slot, so a receiver's tall GIF no longer grows when it
decodes. A video's poster keeps the crop (`mediaSlot`, `VIDEO_MAX_HEIGHT`). Tests: `BubbleMediaTest`'s picture-slot
cases, the `MessageBubblePhotoScreenshot` screenshots.

**Amendment (2026-12-30): a long caption gives a tall picture its full-width bubble back.** The narrow bubble left a
1080 × 2424 screenshot's caption about 136 dp, so a paragraph under one ran down the screen. Signal and Telegram widen
the bubble to the text and crop the picture, which the amendment above rejects. Here a caption that takes more than
`CAPTION_NARROW_LINES` (2) in the narrow slot, and fewer lines at `MEDIA_WIDTH`, widens the slot (`captionWidens`,
`widenedSlot`): the picture keeps its height and is still drawn whole, in the middle, over a blurred, dimmed copy of
itself (`PictureBackdrop`). A picture of `PICTURE_WIDEN_BELOW` (200 dp) or wider stays as it is: a 9:16 photo's
caption would gain 17 dp for two thin strips. The choice reads the message's own words, never a translation or the
filter's notice, so a tap that swaps those does not resize the picture. It reads them as written: a long link counts
in full, though it is drawn shortened, which can widen a bubble by one line's worth. The backdrop is the picture's ThumbHash drawn
stretched, since `Modifier.blur` does nothing before Android 12; it goes through the picture's own fetcher and
decoders, the peer bound (#401) included. A see-through picture gets none, for its ghost would show behind it. The
cost is a second read and a small decode of the blob, once per picture while Coil's memory cache holds it. Tests:
`BubbleMediaTest`, `BorderlessMediaBubbleTest`, `PictureBackdropTest`, the `MessageBubblePhotoLongCaption` and
`MessageBubblePhotoLongLink` screenshots.

Stickers (ADR 2026-11.rk6d), voice notes, files, the tap-to-download card and the location card keep the padding.

**What it costs.** A tall or wide picture loses its edges in the thread. Previews had no picture to show: they now
wrap loaded media in `PreviewMedia`, a Coil preview handler, and the picture's spinner starts settled under
`LocalInspectionMode`, since a preview renders before `onSuccess` recomposes. The trap: a new attachment arm added as
a branch of its own, outside `bubbleArmOf`, would draw without the layout knowing, padded or bled wrongly. Tests:
`BubbleMediaTest` (the slot, the animated slot, the arm order, the flush matrix, the tick's contrast), `BorderlessMediaBubbleTest` (the
pill on the picture, the caption under it within its width, the name above, the card above the body), and the
`MessageBubblePhoto*`, `MessageBubbleVideo` and `MessageBubbleLinkCard` screenshots.
