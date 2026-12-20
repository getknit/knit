---
id: "2026-12.zffz"
slug: a-peer-s-local-photo-is-local-and-never-leaves-the-phone
title: "A peer's local photo is local and never leaves the phone"
date: 2026-12-19
topics: [contacts, ui]
---

# ADR 2026-12.zffz — A peer's local photo is local and never leaves the phone

Status: Accepted (2026-12-19)

**What was observed.** The nickname (ADR 2026-12.ak69) lets the user call someone what they know them as. A face is the
other half of that: a contact who chose a landscape, a logo or no photo at all is hard to find in a list, and a phone's
address book lets its owner pick a picture for anyone. Knit's only faces were the ones peers advertise. Every byte a
face is drawn from lives in `blobs`, and whatever `blobs` holds is served to any peer that asks for its hash
(`BlobStore.servable`, `BlobExchange.serveOrWant`, the `BLOB_HAVE` answer) and reclaimed once no row names it
(`BlobRepository.deleteOrphans`, `deleteIfUnreferenced`).

**What changed.**

- **Storage.** One `peer_local_photos` table (`PeerLocalPhotoEntity`: node id, hash, the bytes, our clock at the write),
  DB v47, carried in a backup. The bytes are in the row and never in `blobs`, so the mesh cannot serve, want or sweep
  them: no exemption has to be remembered anywhere. Not a column on `peers`, for ak69's reasons: `sweepCap` evicts rows
  and every profile upsert replaces the row. The picture is cropped with the own photo's `AvatarCropDialog` and encoded
  by `AvatarStore.encodeLocalFace` to the same 256² JPEG; `hash` is the SHA-256 of those bytes, the namespace a blob's
  hash is in. It is not screened: it comes from the user's own gallery and nobody else sees it, so ADR 2026-10.9rh6's
  reason (a face everyone sees) does not apply.
- **One resolver, two answers.** `PeerDirectory.faceHash` is the user's photo for a peer, else the photo they advertised
  (`PeerEntity.avatarHash`); `publicFaceHash` is theirs alone. Every avatar on this phone reads `faceHash` (lists, the
  chat, the group cluster through `groupFaces`, search, the call screens); a suspend path with no directory reads
  `PeerRepository.faceHash`, and one that draws bytes reads `PeerRepository.faceBytes` (a notification's sender icon
  and conversation face, a transfer offer, an update request, the open-to-chat cue, the conversation shortcuts and the
  call notification: `InboundPipeline`, `MeshManager.postOpenToChat`, `ConversationFaces`, `CallFaces`). `BlobFetcher` finds a
  plaintext hash `blobs` lacks in `peer_local_photos`, so `BlobImage`, `Avatar` and every UI model keep one
  `avatarHash: String?`. An encrypted attachment's hash never falls through to it.
- **What leaves the phone keeps their face.** Nothing on the wire names a face but our own (`settings.ownAvatarHash`).
  The USB control's shown set and `avatar` read the peer rows and `blobs`, so a client asking for a local hash gets
  nothing. `FullscreenImageViewer` has no save or share.
- **What the OS shows on this phone's behalf carries it, on purpose,** as the nickname does: a notification (and what
  it mirrors to), a conversation shortcut, the call notification.
- **A contact signal.** A peer with a local photo never fades (ADR 2026-10.k8ge), as a nicknamed one does.
  `ContactRemover` clears it with the nickname (ADR 2026-09.adgd); a block keeps it, and the blocked peer is still drawn
  with it, since it is the user's picture and not the peer's presentation (ADR 2026-11.nsbf hides theirs).
- **UI.** Profile Details' overflow offers Add or Change photo (never on our own profile), Remove photo while one is set,
  and See their photo while the user's covers one they advertised. Setting one says it is seen only here.

The alternative a reader reaches for first is to store the picture in `blobs` and point the peer row at it. That makes
the promise depend on a hash staying secret, puts it one forgotten sweep or serve path away from being deleted or sent,
and the next profile upsert would overwrite the row anyway.

**What it costs.** About 30 KB a pictured peer in the database and the backup. One more small live query feeding the
directory. Two peers given the same picture store it twice. No wire change, no `WIRE_COMPAT` entry, nothing paired with
knit-ios.

**The trap.** A new site that acts on the blob plane (a want, a serve, a delete, custody) or sends a face anywhere must
read `publicFaceHash` or the row, never `faceHash`, `PeerRepository.faceHash` or `faceBytes`. A renderer that reads
`byNode[id]?.avatarHash` shows the peer's own photo over the user's. Regression: `PeerRepositoryTest`'s local photo
cases (including "never in blobs"), `PeerBoundDecoderTest.aLocalPhotoDrawsByItsHashButNeverForAnEncryptedAttachment`,
`ConversationFacesTest.aDmAndAGroupClusterWearTheUsersOwnPhotoForAPeer`,
`InboundPipelineTest.aDmNotificationWearsTheUsersOwnPhotoForTheSender`, `OfferedConversationsTest`'s local photo case,
`ContactRemoverTest`, `KnitDatabaseMigrationTest` 46 → 47, and the profile's screen and ViewModel tests.
