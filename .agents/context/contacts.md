# Contacts, peers and profiles — which decision governs which symbol

The symbol → ADR routing for who a peer is to this phone: presence tiers, labels, the profile flood, group photos,
contact cards and deep links, contact removal, and the supporter badge a profile carries.

Each entry names the symbols that trigger it and the ADRs to read (`.agents/memory/decisions.md` maps an id to its
file, amendments included). An entry is an index into its ADRs, not a substitute: where they disagree, the ADR wins
and the entry is fixed. `grep` this file for every symbol you touch; `AGENTS.md` routes here instead of carrying these
lines.

## Entries

- **When touching `badge/`, `ProfilePayload.badges` / `BadgeEntry` / `ProfileV2` label 8, `peer_badges` /
  `PeerBadgeEntity`, `data/settings/BadgeStore`, `OkHttpTicketIssuer.issueBadge`, `ui/components/BadgeVisuals` (`BadgeMark`,
  `NameBadgeMark`) or `PeerNameText`'s `badge`:** READ `docs/SUPPORTER_BADGE.md` and ADR 2026-10.r99s (knit-spool-coordinator owns the
  credential's bytes and the route). The badge rides the two sealed profile layouts only, never `ProfileContent`; a
  receiver stores it apart and only a sealed profile replaces it; it is verified when drawn, never only on arrival,
  against the pinned keys in `BadgeKeys`. The
  coordinator's vectors are copied from its SHA, never recomputed. Never log or dump an `r`, a `sub` or a wrapper.
- **When touching `ProfilePayload.meshcoreKey` / `ProfileV2` label 9, `PeerEntity.meshcoreKey` (`peers.meshcoreKey`, DB
  v36), `InboundPipeline.applySealedProfile`'s key line, `MeshcoreKey`, or `MeshManager.meshcoreBoardMap` /
  `MeshcoreBoardMap`, `MeshcoreKey.MEMO_ENTRIES`:** READ ADR 2026-11.gsqu's Stage 4 amendment (and its Stage 5b-1 one for the
  point check's memo and the narrowed fan-out) and `docs/WIRE_COMPAT.md`'s MeshCore-key precedent. The
  MeshCore board a contact drives rides the sealed profile only, never `ProfileContent`, and our own goes only to direct
  contacts (each recipient's copy, with the contact set in the sealed version's fingerprint; every other copy padded to
  the keyed length with `MessageContent.pad`, `MeshcoreProfilePad`): the sealed writer stores it under
  the presentation version gate (absent clears), the cleartext writer never names it, and a key that is not canonical
  32-byte base64 of a full-order Ed25519 point drops the field alone (and so clears it). Compared as bytes. **A routing hint
  only:** it decides which contacts' boards our own board is taught (`meshcoreBoardMap`: `DirectContacts`' set only, so never
  a stranger, a commons poster's automatic accept, a blocked or tag-blocked peer or ourselves; ranked verified, accepted,
  authored; never a row naming our own board's key; a key two live contacts claim is marked contested and neither is
  taught, and a claimant this phone has not heard from for 30 days contests nothing; the version never decides), and **never** who an inbound DM is from — Stage 5 never attributes a DM by the
  board's 6-byte sender prefix; the compact door names its sender by the pair seal's tag and the AEAD alone
  (`LoraDirectSeal`'s trust boundary). Never in a log line, a field-log line, a debug-bridge or USB-control reply
  (`MeshcoreBoardHolder.toString` names no key). `MeshcoreKey.bytesOrNull` memoizes the point check by canonical key string
  (an LRU of `MEMO_ENTRIES`; a cache of a pure function, so no eviction changes an answer); `accepts` stays uncached.
  `MeshManager.bindMeshcoreDirect` is bound before `start()` (bound after, every start mints twice; it logs). Regression: `InboundPipelineTest`'s MeshCore-key cases,
  `MeshcoreClaimTest`, `MeshcoreProfileLabTest`.
- **When touching a presence dot or an online / offline label** (Profile Details, Diagnostics' node
  sections, `Avatar`'s `online` dot on the chat list, the DM header, contacts and group and commons members): the four evidence tiers live in `ui/Reach.kt` — `Direct` is
  `MeshController.neighbors` (a short-range radio saw the peer's own radio), `Indirect` is
  `MeshController.heardIndirectly` (another phone handed us the peer's fresh, signed frame over the radio mesh —
  `mesh/RelayedPresence.kt`, ADR 2026-10.fw8g; presentation only, never a route), `LongRange` is the long-range
  reach set or a spool scope its peer recently pushed to (`mesh/spool/SpoolPresence.kt`, one function the dot
  reads at `PRESENCE_LINGER_MS` = 15 min and the mesh at `SPOOL_COVER_MS` = 15 min), `Known` is a bare profile row — and both labelled
  surfaces derive from `reachOf` so they cannot disagree. READ ADR 2026-09.2ajk before loosening any tier;
  every avatar dot is still binary, from `neighbors` alone (`ChatListViewModel.onlineIds`,
  `ChatViewModel.peerOnline`, the contacts and member rows' `online`).
- **When touching `identity/PeerLabels`' `stale` rule, `data/LabelAnchors`, `data/LabelFade`, `peers.lastSeenAt`,
  `PeerRepository.noteSeen` / `flushSeen`, or `mesh/HeardFrom`:** READ ADR 2026-10.k8ge (and ADR 058 /
  2026-09.wuqj for the labels themselves). A stranger not heard from for a week *gives way* — still labelled apart,
  starting from its whole-universe token count, but no longer suffixing anyone; anchors (accepted, written-to,
  group co-members, verified, self) never go stale, and a new contact signal goes into `labelAnchors` too
  (`LabelAnchorsTest`). The stamp is buffered from `noteVerified` and banked on the metrics tick, never written on
  the inbound path, and `lastSeenAt` is presentation only — never a presence tier, a route, custody or eviction.
- **When touching `NameKey`, `NameKey.isBlankName`, `TextLimits.cleanReceived`, `normalizeSingleLine`'s
  `ART_WHITESPACE_RUN`, or `groupNameForDisplay`:** READ ADR 2026-10.2kfr (and ADR 2026-10.swst for the whitespace
  sets). The key folds the 73 UTS #39 single-letter lookalikes before lowering and drops Cf/Mn/Me, the
  Default_Ignorable ranges and U+2800; display-blank uses the key, wire-blank still uses `isBlank`. A received
  profile name/status is cleaned at store, a group name only where it is drawn (the stored name is what we sign).
  knit-ios mirrors all of it: `vectors/name-key-v1.json` (`NameKeyVectorTest`, and `ArtTextSemanticsTest` on ART)
  is the pin, and every case stays inside Unicode 11.
- **When touching who a bridged room's heard post is drawn as — `MeshOrigin` (`meshcore`, `nameClash`, `peerId`),
  `meshcoreRoomClashKeys`, `meshcoreAuthorLine`, `meshcoreSpeakerKey`, `speakerLabel`'s heard branch,
  `InboundPipeline.heardSpeaker`, `MessageDetailsViewModel`'s sender, or
  `MeshPostOrigin.MESHCORE_NODE`:** READ ADR 2026-11.gsqu's Stage 6 amendment (part 6b) and ADR 2026-09.26q3. A MeshCore
  room post is **never** resolved to a contact, by name or otherwise: its name is a claim anyone on the key can make, ours
  and our board's included. It wears no contact's styling, face or tap. On every one-line surface and in the shade its
  name is always quoted and marked, whatever it matches (the maintainer's call, 2026-11-15); in the bubble, one that
  collides by `NameKey` with "You", the user's name, their board's `Knit xxxx` or any name the screens render for a person
  (a label's text and name included) carries the clash line. Its notification person is `mc:` + SHA-256 of the name, never
  the raw name. (The Meshtastic room's node-number match, `findByLoraNode`, is that
  room's alone.) Regression: `ChatViewModelTest`'s and `ChatMeshRoomTest`'s MeshCore cases, `InboundPipelineTest`'s.
- **When touching `MeshManager.watchReachable`, its `flooded` memo / `refloodKey`, or `PROFILE_REFLOOD_MIN_MS`:**
  READ ADR 2026-09.uc8p. The first-sighting profile flood is the NAN-only key bootstrap; it goes to a peer once
  per (frame id, peer) per `SeenSet.DEFAULT_TTL_MS` — the receivers' own window, so every copy it withholds is
  one they would drop — and a newcomer the 30 s floor skipped is never memoed. Keep `ackSync.onReachable` ahead
  of every throttle (ADR 2026-09.y5f3). Regression: `MeshManagerTest.aLingerFlap…` / `aProfileEditIsReflooded…`.
- **When touching a group's photo — `groupPhotoDecision` / `photoWins` / `settleArrivedGroupPhoto` in
  `InboundPipeline`, `GroupEntity.photoHash` / `photoShownHash`, `GroupDao.awaitingPhoto` /
  `photoHashesNeedingFetch`, `BlobRepository.dropRefusedGroupPhoto`, or `GroupDetailsViewModel`'s set path:**
  READ ADR 2026-09.nxcq. `photoHash` is the photo this device decided on — stored the moment it is heard, and
  the only one `toGroupInfo` advertises — and `photoShownHash` the one that renders, once its bytes are local
  and screened; every surface reads the shown one, and a frame carrying the shown one brings #108 back. A clock
  tie keeps the held photo. The want is the row (no in-memory map), and a refused photo stays decided and keeps
  its verdict so nothing pulls it again. Regression: `AttachmentLabTest`'s two group-photo-pull scenarios.
- **When touching how a group frame's name or photo is decided — `reconcileGroup`'s `senderCurrent`,
  `groupPhotoDecision`'s `senderCurrent`:** READ ADR 2026-11.zpdc. A sender who is not among the members the
  frame leaves us with (in our tombstones, and not rejoined by this frame) changes neither: the frame is read as
  carrying no name and no photo, and is otherwise handled as before. Read the standing from `acceptedRoster`'s
  members, never the stored row (it misses this frame's rejoin) or the frame's `departed` (the sender's word).
  Regression: `InboundPipelineTest`'s leaver cases, `MaliciousForkLabTest.aMemberWhoLeftChangesNeitherTheGroupsPhotoNorItsName`.
- **When touching a peer's photo — `PeerEntity.advertisedAvatar` / `advertisedKnown`, `PeerDao.awaitingAvatar` /
  `facesNeedingFetch` / `clearDanglingFaces` / `advertisedUnknown`, `InboundPipeline.adoptAdvertisedAvatar` /
  `pointPeerAtAvatar` (`FaceGate`) / `onAvatarReceived` / `backfillAdvertisedAvatars` / `releasedByProfile`,
  `BlobRepository.dropRefusedFace` / `refuseAsPhoto`, `photo_refusals`, `MeshManager.rewantFaces` /
  `sendAvatarIfNeeded` / `sentAvatarHashes`, or `BlobExchange.wantFaces` / `claimPush`:** READ ADR 2026-11.4ckq (and ADR
  2026-09.nxcq, whose split it applies). `advertisedAvatar` is the photo the newest profile decided on, recorded at once
  by every profile writer under the presentation watermark, blocked or not; `avatarHash` is the one that renders, bytes
  held and screened. A renderer never reads the advertised one (#108's trap for peers). The want is the row: a landing
  blob is adopted by the rows advertising it, a push only by a row that advertises it or does not know, and a face is
  written only while its bytes are held, read in the write's transaction (`pointPeerAtAvatar`, #269), and the database
  re-arm wants every advertised photo not held for a bounded set of peers (contacts, co-members, conversations, verified,
  heard within a day; those with a reason ahead of the merely heard, 64 at most, fetch only, a quarter of the want table
  left to everything else, never before the start's sweeps). A refused photo keeps its
  verdict (or its over-ceiling refusal) while a row advertises it, never its bytes. A linked author is asked alone
  until NONE, its link going or its push's serve-memo floor, and its push stamps that memo. Regression:
  `PeerFaceLabTest`, `BlockAndRequestLabTest`, `InboundPipelineTest`'s advertised-photo cases.
- **When touching contact cards, the Add-by-link / share-link flow, deep links (`getknit.app/c`,
  `knit://`), or `mesh/IntroSync`:** READ `docs/CONTACT_CARD.md` (the card layout + golden vectors, the
  intro driver's rules, the assetlinks prerequisite) and `docs/SPOOL_PROTOCOL.md` §3.5 (the pair scope);
  decision record ADR 042. The card is versioned by `v` and additive under the WIRE_COMPAT rules; import
  never sets `verified`.
- **When touching `IntroSync`'s answer gate (`mayAnswer`, `onAccepted`, `IntroPurpose`), `ProfilePayload.contactRequest`,
  `data/settings/ContactRequestStore` (`ContactRequests`, `ContactRequestBook`), the accept watcher in `MeshManager`,
  `RatchetSessions.exports`' never-sealed rule, or the "added you" rows in `ui/requests/`:** READ ADR 2026-11.sc3w. An
  intro sent because the user added the peer (link or scan) is marked; an init is answered only once the sender, not
  blocked, is DM-accepted, shares a group we accept, or has been sealed to before, and every accept path answers at once (a
  group's acceptance by any route too: the user's Accept, a contact's post, our own write; ADR 2026-12.ajfq's 2026-12-05
  amendment, #387); a marked intro opened under the active root from
  an unaccepted sender records a request (32 standing, 32 dismissed, no rate); a responder we never sealed on exports no
  scope for an unaccepted peer (#290 for intros); a sealed profile from an unaccepted sender keeps the row's photo. A
  stranger's DM still confirms through the sealed ✓✓. Paired with knit-ios. Regression: `IntroSyncTest`,
  `ContactRequestStoreTest`, `InboundPipelineTest`'s contact-request cases, `RatchetSessionsExportTest`,
  `OneSidedAddLabTest`.
- **When touching what Delete on a group request does — `data/settings/DeclinedGroupStore` (`DeclinedGroups`,
  `DeclinedGroupBook`, `declined_groups`), `InboundSettings.declinedGroups` / `liftDeclinedGroup`,
  `GroupRepository.decline`, `mesh/DeclineGate`, `InboundPipeline.declineOf` / `liftDecline` / `deliverGroupPost`, or
  `groupFrameRefused`'s declined rule:** READ ADR 2026-12.tv8z. A declined group is refused
  on first sight on every roster path; only the user creating or accepting it, or a contact's chat frame both stamped and
  first received here after the decline, brings it back. Never test `sentAt` alone (custody replays a fast clock's frame
  hourly), and `decline` keeps the receive chains `delete` purges. The chat list's delete records no decline. Regression:
  `DeclinedGroupStoreTest`, `DeclineGateTest`, `InboundPipelineTest`'s declined-group cases, `DeclinedGroupLabTest`,
  `MessageRequestsViewModelTest`.
- **When touching a peer's nickname — `PeerNicknameEntity` / `PeerNicknameDao` (`peer_nicknames`, DB v46),
  `PeerRepository.setNickname` / `clearNickname` / `observeNicknames`, `PeerLabels.index`'s `nicknames`,
  `PeerDirectory.publicLabel` / `publicLabels` / `nickname`, `MentionCandidate.nickname`, `ChatRow.senderPublicName`,
  or `ui/profile/NicknameDialog`:** READ ADR 2026-12.ak69. A nickname never leaves the phone: `label()` and
  `labelIndex()` carry it, so anything that puts a peer's name into a frame, a message body, a mention, a quoted reply,
  an intent to another app (`ChatRow.locationPinLabel`), a log or a USB or bridge reply reads `publicLabel` (and `mentionTexts`, which reads the public index). The nickname
  labels its id whatever name a caller passes, is never hidden by Content filtering, clashes like any name, outlives
  the peer row, anchors the peer against the fade, and goes with a contact removal but not a block. Regression:
  `PeerLabelsTest`'s and `PeerRepositoryTest`'s nickname cases, `ChatViewModelTest.aNicknamedSender…`.
- **When touching a peer's local photo — `PeerLocalPhotoEntity` / `PeerLocalPhotoDao` (`peer_local_photos`, DB v47),
  `PeerRepository.setLocalPhoto` / `clearLocalPhoto` / `observeLocalPhotos` / `faceHash` / `faceBytes`,
  `PeerDirectory.faceHash` / `publicFaceHash` / `localFaces`, `AvatarStore.encodeLocalFace`, `BlobFetcher`'s local
  fallback, or a renderer that reads a peer's `avatarHash`:** READ ADR 2026-12.zffz. The photo never leaves the phone:
  its bytes are never in `blobs` (whatever `blobs` holds is served to any asker and swept), so a want, a serve, a
  delete, custody or anything sent reads `publicFaceHash` or the row. Every face this phone draws reads `faceHash` (or
  `faceBytes` for a notification, a shortcut, a call notification); `byNode[id]?.avatarHash` in a renderer skips it. It
  is not screened, outlives the peer row, anchors the peer against the fade, and goes with a contact removal but not a
  block. Regression: `PeerRepositoryTest`'s and `ConversationFacesTest`'s local photo cases,
  `PeerBoundDecoderTest.aLocalPhotoDrawsByItsHashButNeverForAnEncryptedAttachment`.
- **When touching `contacts/ContactRemover`, `ContactRemovals`, the profile's Remove contact (`ContactRemoval`),
  `SettingsStore.unaccept`, `IntroSync.cancel` / `MeshController.cancelIntro`, `contactStanding` /
  `groupsAcceptedOnlyThrough` in `ui/contacts/ContactUniverse.kt`, or what `MeshManager.onCommonsMember`
  accepts:** READ ADR 2026-09.adgd. A contact is derived, so removal clears our own signals — a group that
  rested on the peer is accepted first, the accept is cleared last, the DM thread and our nickname and photo for
  them go (ADR 2026-12.ak69, 2026-12.zffz) — and never the peer row, the session, custody or the block list; nothing
  is sent. A group co-member stays a contact (only their own leave shrinks a roster), and a commons member is accepted
  on first sighting only. A removal runs on the application scope, never the profile's, and records its node id in
  `ContactRemovals` once the writes are done; the app root leaves the deleted DM from that (#415). Regression:
  `ContactRemoverTest`, `ContactUniverseTest`, `BlockAndRequestLabTest`, `NavPopFromTest`.
- **When touching `contacts/DirectContacts` (`directContactIds`), `SettingsStore.acceptFromCommons` /
  `commonsAccepts` / `backfillCommonsAccepts`, or which `settings.accept` a new path calls:** READ ADR 2026-11.xp6d
  ("The presence key"). The presence key goes to direct contacts only: the user's own accepts, verified peers and DM
  threads they wrote in, less blocked node ids and blocked device tags — never group co-members, and never a commons
  poster, whose accept is marked as the commons' in the same edit. A path that accepts on the user's behalf calls
  `accept` (which clears the mark); one that accepts for someone else's act must not. `DirectContacts.sets` is the change
  signal (recomputed on every input emission, never deduplicated); `observe` is `sets` deduplicated, a value for a
  level-triggered reader, and may drop a set another reader saw (the key engine's trigger, `crypto.md`). Regression:
  `DirectContactsTest`, `DirectContactsObserveFoldTest`, `SettingsStoreTest`, `MeshManagerTest`'s commons-member cases.
- **When touching blocking — `SettingsStore.blockedNodeIds` / `blockedDeviceTags` / `block` / `unblock`,
  `data/settings/BlockListStore`, `mesh/BlockListWatch`, `InboundPipeline.rewantOwedFaces` /
  `settleBlockMovedMidProfile`, `InboundPipeline.onBlocked` / `reapplyHeldProfile` / `caughtByDeviceTag` /
  `applyDeviceTagBlockContinuity`, the `blocked` argument of `storeProfileRow`, or the Blocked screen
  (`ui/blocked/`):** READ ADR 010, ADR 2026-09.bts9 and ADR 2026-11.nsbf. A block is presentation only: never custody,
  relay or a key want. It holds the person's name, status and flag as they were, draws their face as the monogram and
  never wants, adopts or keeps their photo; everything that is not presentation (pin, prekey, `updatedAt`, LoRa fields)
  moves as for anyone. The block is decided before the row is written, outside its transaction. An unblock applies the
  held `peer_profiles` frame with no notice and brings the face back from its advertised hash, owed in DataStore
  (`owedFaces`) and re-wanted on every database re-arm until it shows; the watch diffs against the list it last acted
  on (`actedOn`), recording a block before its hook and an unblock after it (#270), holds `BlockListWatch.actingOnBlock`
  while a hook runs (read by `InboundPipeline.unblockOwed`), and `InboundPipeline.onBlocked` re-reads `blockedNodeIds`;
  the storage sweep is the
  backstop for a block made on any path or recorded and not yet acted on. Our own profile and photo still
  go to the person.
  What a block hides stays hidden (`crypto.md`'s `blocked_frames` entry, revision 180).
  A paired change with knit-ios. Regression: `InboundPipelineTest`'s `onBlocked` cases, `BlockListWatchTest`, `MeshManagerTest`'s `blockListWatch`
  cases, `BlockAndRequestLabTest`.
