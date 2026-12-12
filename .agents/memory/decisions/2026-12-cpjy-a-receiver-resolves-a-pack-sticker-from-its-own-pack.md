---
id: "2026-12.cpjy"
slug: a-receiver-resolves-a-pack-sticker-from-its-own-pack
title: "A receiver resolves a pack sticker from its own pack"
date: 2026-12-12
topics: [attachments, wire, crypto, lora, privacy]
---

# ADR 2026-12.cpjy — A receiver resolves a pack sticker from its own pack

Status: Proposed (2026-12-12)

**What was observed.** Two people who have imported the same sticker pack (ADR 2026-12.xhy9) both hold every
sticker's bytes. Yet a pack sticker still costs the mesh its bytes, as any sticker does. Over LoRa the receiver draws
only the ThumbHash (ADR 2026-11.sv25) until a faster plane brings about 30 KB. Over Bluetooth those 30 KB take about
8 s at the 4 KiB/s file budget, and every carrier on the way keeps a copy. The message itself already fits LoRa: a
sticker DM's compact copy measured 83 B of `LORA_DIRECT_PLAINTEXT_BYTES` (168) on 2026-11-24, with its 32 B blob hash
and its 32 B key.

The receiver cannot use its own copy because nothing joins the two:

- A sealed attachment is named by `SHA-256(iv ‖ ciphertext)` under a fresh random key and a random IV
  (`AttachmentCrypto.seal`). Two senders of the same sticker produce unrelated names, and nobody without the blob can
  tell what plaintext a name stands for.
- Pack bytes live in `sticker_pack_items`, deliberately never in `blobs` (xhy9: a blob is served to any asker), and
  nothing indexes them by hash.

The first idea is to name the sticker on the wire: its pack and sticker id. That makes the receiver draw its own art on
the sender's word, which is the wrong trust model for a picture (see the alternatives).

**What changed.**

- **A seal's IV comes from its key.** `AttachmentCrypto.seal` derives the 12-byte IV from the fresh key
  (`HKDF-SHA256(key, info = "knit attachment iv v1")`, the first 12 bytes) instead of drawing it at random. This is
  safe because a key seals exactly one plaintext: identity reuse (ADR 2026-10.mptm) sends the earlier sealed blob
  again and never re-seals under an old key. The blob is still `iv ‖ ciphertext`, and `open` still reads the IV off
  the blob, so every earlier build and iOS opens it unchanged. This applies to every seal, not just stickers, so that
  there is one path.
- **A pack sticker's message carries a hint, `ph`.** It is the first 8 bytes of the SHA-256 of the sticker's plaintext
  bytes: an optional byte string at the next free `MessageContentV2` label (24 on 2026-12-12; a key of 24 or more costs
  2 bytes) and its named-form twin, 11 B in the compact copy. It rides inside the end-to-end envelope, so carriers never
  see it. The sender sets it only when the bytes it sends are a row of one of its own packs (`sendPackSticker`, or a
  saved or recent sticker whose plaintext matches a pack item). Any other sticker would spend 11 B of LoRa on a hint no
  pack can answer. `compactCopyOf` keeps `ph` and sheds the thumb first, as it does today: the thumb is for a receiver
  without the pack, the hint is for one with it. Builds that predate the field ignore it (`ignoreUnknownKeys`). This is
  the additive route of `docs/WIRE_COMPAT.md`, so no wire break is needed.
- **Pack items are indexed by their plaintext.** `sticker_pack_items.plainHash` holds the SHA-256 of `bytes` (indexed).
  The import writes it and the migration fills it for packs already held.
- **The receiver tries its packs before it wants the blob.** In `deliverChat` and `onCarriedFrame`, a sealed sticker
  frame carrying `ph`, whose blob is not held, from an accepted conversation, is resolved this way:
  1. Look up pack items whose `plainHash` starts with `ph`.
  2. For each candidate, seal its bytes again under the frame's key with the derived IV, and compare
     `SHA-256(iv ‖ ciphertext)` to the frame's attachment hash.
  3. On a match, the result is the very blob the sender sent. It enters through `MeshBlobStore.ingest` and runs
     `onObtained`, as `copyFromOwnStore` does, so it is screened, shaped and named (`attachmentPlainHash`) like a pulled
     blob. No want is made.
  4. On a miss, the frame is pulled as ever. A miss is a pack held at another version, a sticker Knit re-encoded
     differently on another phone, a blob sealed before the derived IV, or no pack at all.

  The match proves itself: the 8-byte hint only picks candidates, and the full 32-byte name decides. A truncation
  collision costs one extra seal of about 30 KB.
- **What the sender learns.** A receiver that resolves the sticker never asks for the blob, so the sender can tell it
  holds that sticker. The sender can only produce a name that verifies by holding those exact bytes, so the most it
  learns is "you have a pack sticker I have". Carriers learn nothing tied to a pack: they see a sealed name with no
  key. The lookup reads pack rows only, never `messages.attachmentPlainHash` or the blob store. A hint that could
  match any picture held here would let a contact confirm whether this phone holds a photo they have (mptm's oracle).
- **Not resolved: message requests and rooms.**
  - A frame in a conversation not yet accepted is pulled as today: a stranger learns nothing by sending a sticker.
  - A key-less room post is named by its plaintext already, but serving pack bytes there, or skipping the want, would
    tell anyone which phones hold a pack. That is the oracle xhy9 kept pack bytes out of `blobs` to avoid. A room post
    is pulled as ever.
- **A sticker is still read off its bytes** (ADR 2026-11.rk6d). `ph` is a lookup hint and not a sticker flag: the
  shape still comes from `deriveImageShape` on the resolved bytes, and a frame whose `ph` resolves nothing is just a
  picture to pull.

**The alternatives.**

- **The pack and sticker id on the wire** (`callerPackage/packId/stickerId`): this names the gallery's package in every
  message and takes about 40 B, or a hash of it. Worse, it is the sender's word: a pack at another version, or another
  app's pack under the same ids, would draw different art. The row's blob name would then disagree with what is on
  screen, and a save, a forward or a carry would move the sender's picture under the receiver's art. The plaintext
  hash matches only identical bytes, and it matches them across packs too.
- **Carrying the IV (12 B) instead of deriving it:** this is 12 B more on LoRa for every pack sticker, and it would
  also cover blobs sealed before this change. The derived IV is free, and a sticker sealed under a random IV falls
  back to a pull once.
- **The full 32-byte plaintext hash as the hint:** 24 B more for nothing, since the ciphertext name verifies the match.
- **Convergent encryption** (the key derived from the plaintext), so that two senders of one sticker make one name:
  mptm rejected it. It is a confirmation oracle for anyone who can guess a plaintext.
- **Resolving from any picture held here**, not just pack rows: a contact could confirm whether this phone holds any
  photo they also hold.
- **Drawing a room post from the pack without holding it**, while still wanting the blob: no oracle, and the room's
  sticker shows at once. Left for later: it needs a drawing source that is not the blob store, and rooms reach a phone
  over the internet or the room mirror, where the bytes are cheap.

**What it costs.**

- 11 B on every pack sticker's message, in the compact copy too. A sticker DM with its thumb and the hint is about
  121 B of 168. A reply to one with a short text quote is about 166 B once its thumb is shed, so a quote has 11 B less
  room before the message no longer fits LoRa.
- It only helps when both phones hold byte-identical stickers. A pack that ships clean lossy WebP (`VP8X` + `ALPH` +
  `VP8`, no metadata) passes Knit's sticker door unchanged, so every phone holds the same bytes. On 2026-12-12 all 24
  Knit Kins stickers had that layout, at 27–32 KB. A PNG pack is re-encoded by `Bitmap.compress`, whose output can
  differ across Android versions: those stickers fall back to a pull. `docs/STICKER_PACKS.md` should say that clean
  WebP is what lets a sticker skip the mesh.
- A pack update that changes a sticker's bytes stops old messages' hints from matching; those are pulled.
- The trap: the derived IV is only safe while a key seals one plaintext. A future path that re-seals other bytes under
  a held key (an edit of an attachment, a re-encode under the old identity) would reuse an IV under one key and break
  GCM. Any such path must draw a fresh key.
- The iOS half must derive the same IV before its senders' hints can resolve on Android, and must carry `ph` to resolve
  its own.

The tests that keep this true, still to be written: `AttachmentCryptoTest` (the derived IV is fixed per key, and a
random-IV blob still opens); a golden vector for `ph` in `vectors/`; `StickerPackRepositoryTest` and
`KnitDatabaseMigrationTest` for `plainHash`; `InboundPipelineTest` (a holder makes no want, while a mismatch, a message
request and a room post each want); `CompactCopyTest`'s shed order; and a `mesh/lab/` scenario over a LoRa-only link
in which the pack holder shows the sticker with no `blobreq` and a non-holder pulls it, ending in `assertConverged`.
Owed before it is Accepted: crypto-reviewer on the IV, blobs-reviewer on the ingest, security-reviewer on the oracle
paragraph, and a pack sticker between two lab phones over LoRa alone.
