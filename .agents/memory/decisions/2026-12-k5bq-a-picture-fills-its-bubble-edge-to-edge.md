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

Stickers (ADR 2026-11.rk6d), voice notes, files, the tap-to-download card and the location card keep the padding.

**What it costs.** A tall or wide picture loses its edges in the thread. Previews had no picture to show: they now
wrap loaded media in `PreviewMedia`, a Coil preview handler, and the picture's spinner starts settled under
`LocalInspectionMode`, since a preview renders before `onSuccess` recomposes. The trap: a new attachment arm added as
a branch of its own, outside `bubbleArmOf`, would draw without the layout knowing, padded or bled wrongly. Tests:
`BubbleMediaTest` (the slot, the animated slot, the arm order, the flush matrix, the tick's contrast), `BorderlessMediaBubbleTest` (the
pill on the picture, the caption under it within its width, the name above, the card above the body), and the
`MessageBubblePhoto*`, `MessageBubbleVideo` and `MessageBubbleLinkCard` screenshots.
