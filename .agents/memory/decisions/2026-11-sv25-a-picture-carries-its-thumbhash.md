---
id: "2026-11.sv25"
slug: a-picture-carries-its-thumbhash
title: "A picture carries its ThumbHash"
date: 2026-11-25
topics: [attachments, wire, ui]
---

# ADR 2026-11.sv25 — A picture carries its ThumbHash

Status: Accepted (2026-11-25), experimental (`exp/super-upscaler`)

**What was observed.** A picture's message lands at once, and its bytes trail it. Over Bluetooth a file moves at
4 KiB/s, or 18 KiB/s on a boosted link (ADR 2026-10.2da4). A photo of up to 1280 px is 50–160 KB in the demo set, so
it takes seconds to minutes direct and far longer through carriers. LoRa never carries the bytes, though a picture
DM's compact copy is only 83 B of the 168 (measured 2026-11-24 with `MessageContentV2.encodeOrNull`). Until the bytes
land, the bubble was a 160 dp square with a ring, at no shape in particular. The video poster (ADR 2026-10.hmfe)
already draws a picture before the bytes, but at up to 6 KiB it fits neither LoRa nor the Wi-Fi Aware message plane.
That ADR named a ThumbHash as the cheaper alternative and chose a real picture for video.

**What changed.**

- **The sender encodes.** Every photo, GIF and sticker message (DM, group, room and commons) carries the ThumbHash
  (Evan Wallace's, MIT, ported line for line in `data/image/ThumbHash.kt`) of the exact bytes it sends. Those are the
  bytes after the EXIF strip and Cover faces, upright, first frame. `AttachmentStore` computes it on the fresh-ingest
  path and on the identity-reuse path (`Ingested.thumb`, `ThumbFrom.picture`). A ThumbHash is at most 25 B: a blur,
  an approximate aspect ratio and whether the picture has transparency. Video keeps its poster. Files, voice notes and
  link cards carry none.
- **On the wire** it is one optional byte string, `th`, a byte string forever: `MessageContent` and `ChatContent` by
  name, `MessageContentV2` label 21. It costs 30 B named and 28 B compact, and zero bytes when absent. No existing
  vector moved, and older builds skip the key. `ThumbSerializer` takes any byte string, so a malformed thumb never
  fails the decode of the message around it. Only `ThumbHash.isWellFormed` admits one to be drawn: the exact length
  its header implies, never more than 25 B.
- **The compact LoRa copy drops the thumb before anything else** (`compactCopyOf`), so a copy that fit before still
  fits and the thumb never costs an inline ack. The signed copy still carries it.
- **Measured 2026-11-25 with a 25-B thumb** (`CoordinationPlaneSizeBudgetTest`).
  - On the Wi-Fi Aware plane (3 × 251 B), a v3 photo DM is 389–509 B (244–364 B headroom) and a room photo post
    197–255 B, all with room to spare.
  - On LoRa's compact plaintext (168 B), a bare picture DM is 111 B and a reply to a picture 160 B.
  - A reply quoting a 25-char snippet is 184 B with the thumb and 156 B without, so the shed only puts picture replies
    with snippets of about 10–37 B on the board. Longer ones never rode LoRa anyway.
- **The receiver holds it in memory** (`PreviewThumbs`), keyed by the sender and the message id, and every row reads it
  under its own sender. A thumb is written only once its row is committed, first write wins, as the row does.
- **The bubble draws it** at the picture's approximate shape until the bytes land (`ChatScreen` `ThumbPlaceholder`),
  with the arriving pill over it. That shape seeds the bubble's ratio, so the bubble does not jump when the picture
  decodes.

**The alternatives.**

- **A real thumbnail inline**, like the video poster (6 KiB): it pushes every picture's message off LoRa and the Wi-Fi
  Aware message plane, and so makes the message itself slower.
- **A separate preview blob**: the bubble waits on a second fetch, which is what a preview exists to avoid (hmfe's
  reason).
- **A progressive blob**, where the first bytes of the photo decode to a blur: `AttachmentCrypto` seals the blob as one
  AES-GCM unit, so no prefix opens before the whole has landed. A room's key-less blob can't be checked until its hash
  completes.
- **An upscaler on the receiver**: it invents detail. A desk spike (2026-11-24) changed a sticker's expression from
  24 px.

A blur is honest about being a preview.

**What it costs and what it does not cover.**

- **No DB column, by the maintainer's choice for an experimental branch.** A restart forgets every thumb, and the bubble
  falls back to the arriving card. Each partition drops its oldest entry when full: private (DM, group, our own
  sends) holds 512, public (room, commons) 256. A re-seal or LoRa re-probe after a restart goes out without the thumb.
  A deleted message's thumb goes with it (`LocalMessageDelete`). A blocked or removed contact's thumbs, or a cleared
  chat's, stay in memory until a restart or eviction, with no row left to draw them.
  If this graduates, it takes a column and its own schema version.
- **A thumb shed from a compact copy is back-filled when the signed copy arrives** (`ratchetOnly` and the commit race),
  but not for a v1 first-contact DM or a ratchet peek that misses. That bubble has no preview, which is cosmetic only.
- **A thread's thumbs aren't kept while it is an unaccepted request**, and none comes back once it is accepted.
- **A sealed frame grows by about 30 B**, so its length tells a carrier "picture" (a widening of ADR 035, as a voice
  note's peaks and a video's poster already are).
- **A thumb is not screened**, and a 32 px blur of at most 7 × 7 terms carries no recognisable picture. Still, none is
  drawn:
  - in an unaccepted message-request thread (the pipeline stores none there);
  - on a row the filter hides.

  In a room or commons it is drawn whatever the content filter says (the 2026-11-25 amendment below). Once the bytes
  land the thumb is gone, and the screen decides as before.
- **A thumb is the sender's word, not a check on the bytes.** It never informs a download decision: the
  "Ask before large Bluetooth downloads" card draws none.
- **iOS companion owed:** read `th` (draw it), then emit it.

**Guards.**

- `ThumbHashTest`: known answers from the upstream Java reference, every hash the encoder writes is well formed and
  at most 25 B, and malformed and random bytes are refused by every reader without throwing.
- The `messageContentThumb`, `messageContentV2Thumb` and `chatContentThumb` vectors.
- The byte-identical-without-a-thumb cases in `MessageContentV2Test`.
- `CompactCopyTest`'s shed order.
- `InboundPipelineTest`'s cases on who may write a thumb and where none is stored.
- The `LoraDirectLabTest` and `MaliciousForkLabTest` scenarios.
- `CoordinationPlaneSizeBudgetTest`'s picture frames with a 25-B thumb on the Wi-Fi Aware plane.

## Amendment 2026-11-25 — a room's thumb is drawn whatever the filter says

The first cut hid a room's and a commons' thumb while the content filter was on, reading ADR 2026-10.79j9 (a room
shows nothing it cannot screen) as covering the thumb too. The maintainer lifted that after field use, the thumb
having crossed LoRa as well: a blur of at most 7 x 7 luminance terms and a few colour terms, drawn at 32 px, shows no
explicit detail whatever the picture is. So the Nearby room and the commons draw a thumb as DMs and groups do. The
picture's bytes are still screened when they land, and a flagged picture is hidden behind its card as before, since the
thumb is drawn only while the bytes are on their way. 79j9 still governs the bytes. Guard:
`ChatViewModelTest.aRoomPictureDrawsItsThumbWhateverTheContentFilterSays`.
