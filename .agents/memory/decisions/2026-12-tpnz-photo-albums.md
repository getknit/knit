---
id: "2026-12.tpnz"
slug: photo-albums
title: "Photo albums: one message per picture, tagged"
date: 2026-12-11
topics: [messages, wire]
---

# ADR 2026-12.tpnz — Photo albums: one message per picture, tagged

Status: Accepted (2026-12-11; sending on in every build from 2.15.0, the 2026-12-23 amendment; receiving and drawing
always on)

**What was observed.** The photo button took one picture, and a message carried exactly one attachment. Five holiday
photos meant five picks and five full-width bubbles, where other messengers pick several at once and draw them as one
grid. The maintainer asked for the same, and on 2026-12-11 chose:

- a tag on the wire over a guess from timing, so the grouping is exact and survives out-of-order arrival;
- one caption for the album, drawn once under the grid.

**What changed.** Several photos picked at once (up to `Album.MAX_PICK`, 10) go as one ordinary message per picture, in
order, each carrying the same five-byte tag `al`: a 4-byte album id drawn from `SecureRandom`, then one byte with the
picture's index in its high nibble and `count - 1` in its low one. It is `MessageContentV2` label 23 and the named key
`"al"`, sealed in a DM or group and cleartext in a room or commons post. The caption, its mentions, styles, declared
languages and the reply ride on the last picture. The row keeps the place in three columns (`albumId`, `albumIndex`,
`albumCount`, DB v45), and `sealedContent` maps them back, so every re-seal keeps the tag.

A receiver admits a tag only as exactly five bytes naming an index inside a count of 2 to 16, beside an image
(`Album.ofWire`, `admittedAlbum`), at both content decoders, at room delivery and at the sender's own seal. Anything else
is dropped alone, never the message. The thread folds one sender's adjacent rows that share an id into one `AlbumItem`.
The grid is shaped by the album's count, not by how many pictures have landed, so it does not reshape as they arrive.
It stands on the last row, the caption's: its menu, reactions, quote and time are that row's, and Delete removes every
picture. Each tile is cropped to its cell, the one exception to ADR 2026-12.k5bq's whole picture. The viewer swipes
through the held pictures, each drawn whole.

The alternatives, and why not:

- **One message holding several attachments.** Every layer is per message and per blob: custody, the blob exchange,
  screening, Cover faces, ThumbHash, LoRa references and receipts. An older build, and knit-ios before its mirror, would
  draw the first picture and lose the rest. With a tag on each picture, an older build draws every picture as its own
  bubble, which is what it drew before.
- **Grouping by timing alone** (the same sender, a few seconds apart). No wire change, but the mesh delivers out of
  order, two separate sends seconds apart would merge, and a grid could not know how many pictures it is waiting for.
- **A capability bit.** The fallback above is already the right one.

**What it costs.** 7 bytes per picture in the compact layout, 9 named, and nothing on anything sent alone, which the
hand-written hex in `MessageContentTest` pins. In the room a listener learns which posts one person sent together, which
their timing already told. N pictures are N frames of air over LoRa, as N single sends were. One notification per album:
its first picture to land says how many it holds, a later one notifies only for its caption. The memo that decides this
is in memory, so a restart costs at most one more line.

**What it does not cover.** Videos are never tiles: a multiple pick leaves them out, with a word. A sticker is never a
tile. A quote of an album names the picture it answered, not the album.

**The trap.** The tag is the sender's word. It is a drawing hint and never a trust, routing, custody or download input,
and ids are compared only within one sender's rows, so a forged tag can only rearrange its own sender's pictures. Never
key a grid, a delete or a notification on the id alone. The guards: `AlbumTest`, `MessageContentTest`'s album block and
mapping guard, `GoldenVectorTest`, `InboundPipelineTest`'s album block, `ThreadItemsTest`'s album block (another sender
under the same id draws its own grid), and `AlbumLabTest`, whose oracle reads each row's place beside its words.

## Amendment 2026-12-23: sending ships in 2.15.0

2.15.0-alpha.1 and 2.15.0 carried sending through `gradle.properties`. The maintainer asked for it on for good, so
`photoAlbums` now defaults to true in every build type in `app/build.gradle.kts`, where F-Droid's -P-free rebuild reads
it. The slim APK keeps it, as 2.15.0's did: it packages nothing. `-PphotoAlbums=false` still turns it off.
