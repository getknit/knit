# Blob exchange and custody — which decision governs which symbol

The symbol → ADR routing for how an attachment's bytes move between phones (`BlobExchange`, the holder query, the
carrier's pull, the parked ask, the resumed prefix, the progress reports) and for store-and-forward custody (what
`ForwardStore` keeps, what the digest folds, what `ForwardSync` and `KeyExchange` serve, what `PendingInbound`
parks). The `blobs-owner` reads it before it writes and the `blobs-reviewer` before it judges (both in
`.agents/personas/`); `AGENTS.md` points here instead of carrying these lines. Each entry names the symbols that
trigger it, the ADRs to read (`.agents/memory/decisions.md` maps an id to its file, amendments included) and, where
there is one, the section of `.agents/context/store-and-forward.md`, `docs/PICTURE_FETCH_BLUETOOTH.md` or
`.agents/context/mesh-transport.md` that explains the mechanism. An entry is an index into its ADRs, not a
substitute: where they disagree, the ADR wins and the entry is fixed. The invariants themselves are binding in
`.agents/rules/mesh.md` (the custody, "served only to a fresh ask", holder-query, picture-fan-out, resume and
re-want bullets).

Adjacent routing that stays where its owner is, because another subsystem owns it:

- **How fast a link is fed** — the pace budget, feed window and link boost (ADRs 2026-10.8jwn, 5buf, 2da4),
  `FramedLink`, `LinkCrossings`: `.agents/context/bluetooth.md`. A blob change that moves a `FramedLink` line owes
  `bluetooth-reviewer` too.
- **The Wi-Fi Aware reconcile and bulk gates** (`digestSyncWanted`, `bulkSyncWanted`, the file route's NAN arm):
  `.agents/context/wifi-aware.md`.
- **The LoRa backfill and bridge custody window** (ADRs 044, 054, 2026-09.rre4, zkma, y8pu): `.agents/context/lora.md`
  — a board carries a frame and never a blob.
- **The spool's attachment class and its deferral** (ADRs 021, 2026-09.xmte, p7j8, e8yw, 2026-10.vy27; the accounting of ADR 062):
  `.agents/context/spool.md` and `docs/SPOOL_PROTOCOL.md` §4.5 / §9.5. `AttachmentDeferPolicy.noteRadioArrival`
  is fed from `MeshManager.watchIncomingFiles` ahead of the store write, and must stay ahead of it.
- **Receive-side screening** — `MeshBlobStore.ingest`, `BlobStore.storing`, a held-but-refused avatar (#109): the
  receive-side screening entry in `.agents/context/moderation.md` and `docs/CONTENT_MODERATION.md` §3. "Held" means "screened".
- **Group-tick escalation into custody** (ADR 033) and the sealed-tick seal-once cache: `.agents/context/crypto.md`;
  the room tick's ride hold (ADR 2026-09.y5f3) and `MeshRouter.handOn` (2026-09.wkbk): their entry in `.agents/context/spool.md`.
- **The Your mesh ledger's hooks** (`onRelayed` / `onServed`, `ForwardDao.observeCarriedForOthers`, ADR
  2026-09.2v2t), **the heal basket's custody replay** (`replayUndeliveredGroupCustody`, ADR 2026-09.6st4), **the chat's
  blob-size subscription** (ADR 2026-09.fjcw), **the profile re-flood memo** (ADR 2026-09.uc8p) and **the picture's
  bytes before they are sealed** (`ImageStrip`, ADRs 2026-10.unqn and 8hmx): their own entries in `.agents/context/`
  (`app-shell.md`, `service.md`, `messages.md`, `contacts.md`).

## Entries

- **When touching `mesh/BlobExchange`, `FramedLink`'s `rxKey` / pending-file count, `MeshTransport.arrivingFiles` /
  `fileInFlightTo`, or what re-asks for a blob (`rewantMissingBlobs`, the tick's `reask`):** READ ADR 2026-09.4tx5
  (and 2026-09.ptv8 for the database re-arm). A blob is served only to a fresh ask — nothing is pushed to a peer that
  did not just ask, there is no wanter set — and "is it on the way" is a read of the link (and of the store,
  `BlobStore.storing`: a blob is screened before it is held, #109), never a memo with a TTL: the receiver stays quiet
  for a hash whose header is in (and, past its end, until the consumer has taken it with `MeshTransport.fileTaken`;
  every read runs link, then `storing`, then held, #138), the holder refuses a re-ask for a key still queued or
  streaming to that peer. The Bluetooth stack's buffer sits between those reads (ADR 2026-10.nxfb, #121): a peer asked
  before is not asked again while its file is streaming in (`fileArrivingFrom`), and a file the link fed in full stays
  in flight while the link goes on feeding that peer. The lab pins it with `LabTransport.holdFiles` and the `files`
  recorder (one copy per (hash, link)).
- **Before touching `BlobExchange.want`'s hints, its round (`decide`, `FIRST_ASK_GRACE_MS`, `ROUND_MS`) or
  `MeshTransport.bulkRouteTo`:** READ ADR 2026-10.f7gg — a round asks the likeliest holder alone (author, then Wi-Fi
  Aware linked, then reachable, then the source hop) and widens to everyone only after its grace, because every holder
  serves a fresh ask; there is no negative answer on the wire, so never make it one-at-a-time without one. A link-up
  clears its newcomer's asks (`BlobExchange.linked`), since an ask can die with a link. Lab: `BlobFirstAskLabTest`.
- **Before touching the proof query — `BlobExchange.confirmHeld` / `onPeerHolds` / `PROOF_FLOOR_MS`, the proof branch
  of `onHaveAnswer` (its `plane`), `onReceived`'s result, `MeshManager.askHolder`, `DeliveryPlane.provesHold`, what
  writes `attachment_holders` (`BlobRepository.recordHolder`) or how `ScopeSync` settles a proof (`LocalPass.PROVED`,
  `provedUploads`, outside the timed recheck, #369):** READ ADR 2026-10.vy27 (amending ADR 021). A DM
  photo's sender asks its linked recipient with the ordinary holder query whether it holds a photo of ours; a
  `HAVE`/`SENDING` answering that query over a radio or a contact's direct link (`DeliveryPlane.provesHold`, ADR
  2026-10.a5yj) is the proof that keeps the photo off every spool for good. Proof queries never touch a want, and a want's answer never proves; the recipient's own proof is written only after
  `onReceived` reports the store took the bytes, never on the arrival memo. A DM photo no spool would take, which a
  contact's direct link was opened for, is asked about by the link demand (`LinkHolderProof`,
  `MeshManager.proveStuckOverLinks`, `.agents/context/direct-links.md`), since the spool plane settled it first. Lab:
  `PhotoProofLabTest.aPhotoItsRecipientHoldsNeverGoesUpEvenAfterThePeersPart`,
  `InternetLinkLabTest.aPhotoNoRelayWillTakeOpensALinkAtOnceAndCrossesIt`; unit: `BlobHolderQueryTest`'s proof cases,
  `LinkHolderProofTest`.
- **Before touching who the unsigned blob control is taken from — `InboundPipeline.verifyInbound`'s
  `isUnsignedPointToPoint` branch, `InboundPipeline.handleBlobFrame`, `InboundFrame.onLink`, the `onLink` that
  `MeshRouter.handleInbound` hands `onDeliver`, or `DropReason.BLOB_CONTROL_NOT_FROM_LINK`:** READ ADR 2026-11.264w.
  The five types (`blobreq`, `blobhave`, `blobhas`, `blobprog`, `blobcancel`) are unsigned, so only the link they came
  in on names their sender: one is acted on only when it arrived on a link (only `FramedLink.handleFrame` sets
  `onLink`: L2CAP, a Wi-Fi Aware NDP socket, a direct link) and its `senderId` is that link's id. The one gate sits in
  `verifyInbound` after the flood refusal and before `noteVerified`; `handleBlobFrame` trusts `fromNodeId`, and
  `MeshMetrics.onBlobAskHandled` counts only an accepted ask. The side channel, NAN's hop-less fast frames, LoRa, the
  spool and every replay leave `onLink` false; so do the lab's `hearPage` and any test fake that is not a link. iOS
  mirror: `isFromItsLink` and its drop reason `blobControlNotFromLink` (knit-ios #25). Unit: `InboundPipelineTest`'s
  `blobControlHeardOffALink…`, `aBlobRequestNamingSomeoneElseOnALink…`.
- **Before touching the holder query — `BlobExchange.onHaveQuery` / `onHaveAnswer` / `decide` / `wantAll`,
  `FrameType.BLOB_HAVE` / `BLOB_HAS` / `isUnsignedPointToPoint` (and its flood guard in `MeshRouter.scheduleRelay`),
  `BlobHaveContent` / `BlobHasContent`, `Protocol.CAP_BLOB_HAVE`, `BlobStore.servable`, `MeshTransport.feedingLoad` / `slowLinkTo`, or
  `BuildConfig.BLOB_QUERY`:** READ ADR 2026-10.6e5t — a neighbour whose link carries the bit is queried first, the
  best holder by plane and load asked alone, a silent one confirmed then held to its ask's floor (the amendment of
  2026-10-06, #140: only a no, a gone link or the floor moves on; waits stretch to the neighbour's measured round
  trip); the rest keep f7gg's round. A query is not an ask (it serves, pulls and stamps nothing), HAVE is the serve
  predicate read without materialising, SENDING peeks the memo, an unknown state is never HAVE (PARTIAL is reserved
  for a range ask), every build answers and the asking is on in every build since 2026-10-08
  (`BuildConfig.BLOB_QUERY`). Wire change: the iOS port owes the responder as a companion change. Step 4's
  pull-through is bounded by ADR 2026-10.2drc (the next entry). Lab: `BlobHaveLabTest`; unit: `BlobHolderQueryTest`.
- **Before touching the pull-through's budget and deadline — `BlobReqContent.pull` / `until`, `BlobExchange.PULL_BUDGET`,
  `budgetOf`, `noteAsker`, `pullNewcomers`, `Want.budget` / `until` / `freshLinks`, `PullThroughGate`, `wantAll`'s
  `until`, the `sentAt` / `dm` of `AttachmentFetchRow`, `deliveredFetch`'s deadline, `CarriedAttachment.sentAt`,
  `ForwardStore.attachmentsNeedingFetch(now)`, `ParkedAsk.ask`, `BlobEvent.PullWithheld` / `EchoDeclined`, `Want.dead`'s blind
  half, `Want.cycleGap`'s long backoff (`LONG_DEAD_MS`, `MAX_LONG_BACKOFF_SHIFT`, `Want.longDead`):** READ ADR 2026-10.2drc (#195).
  Every `blobreq` carries how many phones deep it may still pull, the receiver counted, and the root's deadline. A want
  of our own mints `PULL_BUDGET` (3); a neighbour that lacks the blob wants it with one less, and an absent field (an
  older build, the iOS port today) is a fetch only and never refreshes a want. An ask keeps a want alive only when it
  carries at least the want's own budget, so only a root mints liveness: no local rule could tell a root's ask from an echo's, and each one tried
  in review opened another loop. The deadline is a DM's custody window from its latest row (`PullThroughGate.until`);
  past it nobody pulls or makes an echo. A pull never needed a carrier, so reach to a far end two or more hops away is
  the cost. Past two lead-less cycles a blind cycle that brought nothing is dead (amending f7gg), and a streak dead for a
  day backs off into hours, fast-only wants excepted; since the 2026-10-19 amendment so does one past its own deadline
  once it reaches the 6 min ceiling (`Want.longDead`), since a restart forgets the day's streak but never the deadline. Wire change: two vectors added; the iOS port owes the fields and
  rules as a companion change. Lab: `StrandedAttachmentLabTest`, `PullBudgetLabTest`; unit: `BlobHolderQueryTest`, `PullThroughGateTest`,
  `WireSerializationTest`, `GoldenVectorTest`.
- **Before touching `CarrierPullPolicy`, `ForwardStore.carriedAttachments`, what `onCarriedFrame` /
  `rewantMissingBlobs` hold back, `BlobExchange`'s parked asks (`parkBehindFeed`, `waitsBehindFeed`, `serveParked`),
  or `answersIn`'s author rule:** READ ADR 2026-10.g24x. A carrier leaves a DM's picture to its linked recipient for
  up to 10 min, and a group's it is not in to the members while the author is linked (never a member's own copy,
  #132), a holder feeds one 1M/2M copy of a blob at a time, and a linked author's HAVE decides the fetch. Lab:
  `PictureFanoutLabTest`.
- **Before touching `blobprog` / `BlobProgressContent`, `blobcancel` / `BlobCancelContent`, `FramedLink.cancelQueued`,
  `BlobHasItem.eta`, `FeedMeter`, `FramedLink.feed` / `onProgress` / `onRxProgress`, `MeshTransport.fileFeed` /
  `expectedFileRate` / `fileProgress`, or how long a parked ask or a held asker waits:** READ ADR 2026-10.nsr7. A
  file's receiver reports what it holds every 2 s by its own clock, the sender measures the drain from it, and a
  parked ask waits for a live feed however long (no bound of its own) until it ends, stalls (15 s with no progress) or
  passes its deadline (first measured ETA × 1.25 + 30 s); the fastest asker goes next, and one goes beside a feed only
  when its own copy would end first. Members go before carriers — the members of every conversation naming the blob
  (`BlobExchange.addresseesAcross`, the 2026-10-27 amendment) — and an asker lets go of a neighbour its ask found
  lacking the blob, or whose other stream to it has more than 30 s left while an idle holder waits, withdrawing its
  ask with a `blobcancel` (the amendments). The meter believes a report only up to the bytes it wrote, at no more than
  64 KiB/s a sample (#158). Phase 2 (an in-flight window instead of the pace caps) is built as ADR
  2026-10.5buf.
- **Before touching `FramedLink.rxFile`, `ArrivingFile`, `FileHeaderWire.size`, `MeshController.arrivals` /
  `arrivalTicker`, `ChatViewModel.arrivals` or `ui/chat/ArrivalIndicator`:** READ ADR 2026-10.y9qh — the chat's
  progress ring is the same read of the link (bytes in, and the size the header declared: a label, never a bound),
  polled only while an attachment the window shows is awaited, finite on screen, and a `size` that will not decode
  costs the label, never the file.
- **Before touching `PartialBlobs`, `mesh/link/FileIntake`, `BlobReqContent.offset` / `FileHeaderWire.offset`, or what
  `FramedLink.close()` keeps:** READ ADR 2026-10.wtyc — a link cut mid-stream keeps an attachment's prefix
  (session-scoped, keep-the-longer, never written in place), the ask names its length, the holder streams the tail
  (`size` is the tail's; the whole is `offset + size`), and a spliced file that fails its hash drops the prefix and
  re-asks from 0. Receive-side changes go through `FileIntake` under the link's lock. A link takes one resumed header
  per key per `FileIntake.RESUME_WINDOW_MS` (the ask round), refused before its prefix opens (the amendment, #161).
- **Before touching a profile photo's want — `BlobExchange.want`'s `pushedBy`, `pushedPool` (`Want.pushedBy` /
  `pushedSince` / `pushedReleased`), `wantFaces` / `makeRoom`, `claimPush` / `forgetPush`, or the faces
  `MeshManager.rewantMissingBlobs` steps (`rewantFaces`, `FACE_REWANT_CAP`):** READ ADR 2026-11.4ckq (with 4tx5, g24x
  and ptv8). The database re-arm wants each advertised peer photo whose bytes are not held, after the attachments,
  bounded (64, and never the last quarter of the want table; a face gives its place up to any other want, so a crowd of
  faces never evicts an attachment's want, #195; contacts before strangers), each fetch only so it makes no echo want in
  a neighbour's table. A fetch standing on another linked holder when the author links runs on; the hold starts after it. A face's own person is asked alone while a radio links them, since
  their push may sit in their stack buffer (#121): the hold ends only on their NONE, their link going, or their push's
  serve-memo window from the first step on this link, never while they stream to us, and never on the 5 s grace. The
  push stamps the serve memo (`hash|peer`), so an ask that crosses it is answered SENDING and a lost push is served on the
  next round. Lab: `PeerFaceLabTest`; unit: `BlobExchangeTest`'s face cases. The row side (the advertised column, the
  push gate, the durable refusal) is `.agents/context/contacts.md`'s peer-photo entry.
- **When touching `data/AttachmentIdentities`, `messages.attachmentPlainHash` / `attachmentSourceHash`,
  `AttachmentStore.ingestPicked` or its reuse check, `AttachmentStore.Ingested.reuse`, `MeshManager.sealAttachment`,
  `InboundPipeline.copyFromOwnStore`, or `MessageDao.sealedHolding`:** READ ADR 2026-10.mptm. A phone seals a
  plaintext once: a pick it already holds goes out as that identity (a sealed copy's hash and key, or a room picture's
  plaintext hash with no key — key-less first, then earliest), its bytes unchanged. A key-less frame naming a
  plaintext held sealed is shown from our own copy (through `MeshBlobStore.ingest`) **only when its author was party
  to the conversation that copy came through** — never from `BlobExchange.want`, which an unsigned `blobreq` or a
  stranger's post reaches: that would be a confirmation oracle. The plaintext name is recorded at send, on arrival and
  on save, never by a bulk decrypt, and `identityFor` must skip a sealed row without one. Carriers see equality on
  purpose; convergent encryption was rejected. Lab: `AttachmentReuseLabTest`.
- **Before touching the fast-only want — `BlobExchange.want` / `wantAll`'s `fastOnly` and `approved`, `Want.dead`'s
  fast-only half, `BlobReqContent.fastOnly`, `FileMeta.fastOnly` / `onDropped`, `CompositeMeshTransport.sendFile`'s
  fast-only route, `CompositeMeshTransport.fastLinked` / `BlobExchange.fastLinkUp`, `CarriedAttachment.roster`,
  `BluetoothFetchGate`, `MessageDao.attachmentFetchRows`, `MeshController.downloadAttachment`,
  `messages.attachmentFetchApproved`, or what `rewantMissingBlobs`, `InboundPipeline.onCarriedFrame` and `deliverChat`
  pass as the flag, or `Candidate.freeLink` / `linkRides`, `fastRoutesOf`, `refusesFastOnly`, `Want.linkableSince`,
  `InternetGate.isMetered`:** READ ADR 2026-10.js2p and ADR 2026-10.a5yj's 2026-10-31 amendment. An attachment every
  row of which declares over the user's Bluetooth download limit, untapped, is fetched only over Wi-Fi Aware, or over a
  contact's direct link while this phone's network is unmetered (read when an ask is decided, never mid-stream; the
  holder serves a link peer's fast-only ask whatever its own metering) — the rule folds per row in Kotlin, so a
  stranger's row cannot hold a contact's. A fast-only want queries, asks and pulls through only a neighbour linked or reachable on that
  plane; with none it asks nobody and stamps nothing (never a blind ask of a Bluetooth holder); a cycle that asked and
  still wants it is dead and backs off; a Wi-Fi Aware link coming up — seen per holder, at the edge, even to a neighbour
  already linked over Bluetooth — asks that holder again at once, and resets nothing else (links flap per sync). The holder serves over a live link or one it
  raises, else drops it (`file route: … fast-only — dropped`) and forgets the serve. The flag is re-derived from the
  rows on every re-arm and limit change, the re-arms and the tap's want run under one mutex (the tap's approval before
  it, on the manager's scope), and the tap is sticky in the exchange; a neighbour's ask sets the flag only on a want it creates. An unopened frame addressed to us — by its own roster
  for a group, never by group rows alone — is not wanted by custody (delivery follows; the tick holds one that never
  opens to Wi-Fi Aware, only when every carried frame naming the hash is ours). A room post declares its size in the
  clear since ADR 2026-10.hmfe (`ChatContent.attachmentSize`, the sealed path's `declaresSize` rule): it is every node's,
  so `onCarriedFrame` — which runs ahead of `deliverChat` — judges it by that size folded with the rows, and the tick
  counts a carried room post no row names (`CarriedAttachment.declaredSize`, read off its signed bytes) as ours when it
  declares over the limit; a post declaring nothing is never held. The re-arm reads custody before the rows, since
  custody's read loads that size only while no row names the hash, and holds what it cannot judge between its reads
  (`CarriedAttachment.rowCovered`, a frame trimmed between custody's two reads) until the next re-arm (js2p's
  2026-10-19 amendment). It takes a read mark first (`BlobExchange.rearmMark`, passed to `wantAll`'s `readMark`): a want
  of ours re-derived from every row since (a delivery, the tap: `Want.rederivedSeq`) keeps its flag and `until` against
  that pass, and a carried frame's want is not protected (js2p's 2026-11-10 amendment, #291).
  Lab: `LargeAttachmentLabTest`, `LinkDownloadLimitLabTest` (over a direct link), `AttachmentLabTest`'s two #132 cases, `RestoreLabTest`'s re-arm mark case (#291); unit: `BlobExchangeTest`'s fast-only cases,
  `CompositeMeshTransportTest`, `BluetoothFetchGateTest`.
- **Before touching `RequestHold` / `AcceptanceSnapshot`, `AttachmentFetchRow.conversationId`,
  `CarriedAttachment.departed`, what `InboundPipeline.deliveredFetch` / `foldFetch` / `onCarriedFrame` /
  `settleGroupPhotoBlobs` or `MeshManager.rewantMissingBlobs` (`heldForRequests`, `groupPhotosToFetch`,
  `carriedVerdict`) want for a conversation nobody accepted, `MeshManager.requestHeld` / `echoGate` (`EchoGate`,
  `ECHO_GATE_MEMO`), `BlobRepository.requestOnlyBlobs` / `dropRequestOnly` (`keptFromSweeps`, `pinnedOutsideMessages`,
  `namedOnlyByRequests`), `BlobDao.requestBlobCandidates` / `countFetchingRows`, `MeshManager.dropRequestOnlyBlobs`,
  `RequestHold.carriedForOthers` (also read by `MeshManager.unopenedForUs`, #291), the carrier budget's `carrierBytes`, `ForwardStore.carriedAttachmentsNaming`, `ScopeBlobs.accepted` / `held`, the
  acceptance collector on `acceptedConversations` and the verified ids, or `MeshMetrics.Files.requestHolds` / `acceptanceRearms` / `carrierPullsOverBudget`, or `MeshLab.befriend`:** READ ADR
  2026-11.qu98 (with 009, 018, 2026-10.js2p, 2026-10.g24x). The hold covers only our own pull of a request's bytes for
  ourselves: an attachment is held while every row naming it is not ours, not tapped and in a conversation
  `Conversations.isAccepted` does not accept. A custodied DM to us, or a frame of a group whose roster is only us and
  its sender, is held by the same rule; we are a member by `members ∪ departed` or a group we hold, never the
  stranger's roster alone. Anything else (a frame for somebody else, a request group naming a third member) goes by the
  carrier rules, even under a Bluetooth limit, and a blob only held rows name counts toward the carrier budget and is
  evicted as carrier bytes. That drop keeps every orphan-sweep guard (our own avatar, which never counts, a blob stored
  this process, a group photo, a saved sticker, ADR 2026-11.rk6d), re-reads acceptance just before it and the rows
  inside its write. The
  echo declines a held hash (`EchoDeclined`) after reading custody too, and wants any group photo under
  `FileIntake.MAX_AVATAR_BYTES`; its per-hash memo lasts one `ROUND_MS` and the collector clears it, the re-arm never
  reads it. The spool drops a held hash from its candidates without settling it. The fast-only verdict comes from the
  releasing rows only. Author and `until` come from `RequestHold.judging` / `askedFirst` (the 2026-11-14 amendment,
  #321): the rows of ours or of an accepted conversation, the tapped ones only with none of those, and never a blocked
  sender's row as the author; `MeshManager.downloadAttachment`, the re-arm, `InboundPipeline.foldFetch` and
  `onCarriedFrame`'s `CarriedRequest.Released` all read them, and the fast plane (`expectBulkTransfer`) is armed toward
  that author alone. Custody, relay, acks and `CarrierPullPolicy`'s inputs never read acceptance. Unasked pushes: #277. Lab: `BlockAndRequestLabTest`, `MaliciousForkLabTest`'s request
  cases; unit: `RequestHoldTest`, `BlobDaoTest`, `BlobRepositoryTest`'s request cases,
  `MeshManagerTest.theRequestSweepRereadsAcceptanceJustBeforeItDrops` and its three #321 cases.
- **When touching `KeyExchange`'s cache / `profileFor` / `serveKey`, `peer_profiles` (`PeerProfileEntity`,
  `PeerRepository.recordProfileFrame`), or the key-ahead in `ForwardSync.onDigest` (`KeyExchange.keyFor` / `sendKey`):** READ ADR
  2026-09.g64k (it closes the case ADR 2026-09.9xuu set aside). A carrier keeps the signed profile each pin came from,
  so it can prove the key of anyone whose frames it serves after a restart and after custody lost the profile. A key
  goes point to point, never flooded, and only to a peer holding none of that sender's frames we hold. Don't fold the
  frame into `peers` (a `ByteArray` breaks its equality), and don't keep the profile in custody past the quota or TTL
  (that moves the convergent quota rule). Regression: `StrangerBacklogLabTest`, `ForwardSyncTest`'s
  `onDigestServes…Key…` cases.
- **When touching `KeyExchange`'s post-quantum asks and answers — `PqAskPlanner`, `PqAnswerGate`, `StoredPqKeys`,
  `onRequest(…, pq, …)`, `onPqKeysPinned`, `onPqTick`, or the injected `pqWants` / `pqCapable` / `storedPqKeys` /
  `acceptsPeer`:** READ ADR 2026-11.d97g and the pqxdh contract's §5. `pqkeys` is not custodial and never feeds
  `keyFor` / `serveKey`. Wants are derived from the database on every pass (link-up, heal, the 60 s tick), never on
  the profile pin, and live in their own bounded table, apart from `missing` / `wanters`. A want is asked after a grace,
  of the linked author alone for two asks, then of the `CAP_PQ` neighbours beside it, widening, with a cooldown that
  backs off to the heal period. A holder answers only at or above the wanted version, the author for its own id; it
  never forwards an ask and keeps no wanters. Each asker has its own byte budget, and askers outside the keep set
  also draw on an overall bucket, so a crowd of fresh keys can't starve a kept peer. The serve memo stays under the
  asker's first cooldown. Only a genuine link-up (`onNeighborAdded`) waives the cooldown, for that newcomer alone: the 60 s
  re-offer runs `onPqTick` once and hands each neighbour to `reaskMissing` (profiles only), never `onNeighborAdded`, or one
  round asked every `CAP_PQ` neighbour at once. A want whose author's classical key is unpinned (`pinned`, the pin store) is not asked until
  it pins (its answer would drop `NO_SENDER_KEY`, and the memo withhold the re-serve). A `pqkeys` answer keys apart from its flood in `FrameKey` (the `a:`
  namespace), so `LinkCrossings` writes it on a link its flood crossed; a profile does not (its key-ahead and custody copy
  share a digest round). Wired in `MeshManager` (`pqWants`, `storedPqKeys`, `pqKeepSet`, `onPqTick` on the 60 s re-offer)
  and the pipeline's `keyreq` arm (`pq` read up to 32); an answer reuses its flood's id, so `pqWants` reopens a `pqkeys` id
  the pipeline dropped unread (`InboundPipeline.reopenPqKeysFor`). Unit: `KeyExchangePqTest`.
- **When touching `ForwardRepository`'s quotas or TTLs (`DEFAULT_MAX_ROWS` / `_PER_SENDER` / `_PER_GROUP` /
  `_BROADCAST`, `DEFAULT_MAX_SIGNED_BYTES`, `DEFAULT_TTL_MS`, `DEFAULT_BROADCAST_TTL_MS`), its eviction order (`insertAndTrim`,
  `ForwardDao.largestBucketRows` with `CapEviction`, `evictOldestBy*`), its group gate (`ForwardRepository.carriesGroup`), `StoreDigest`,
  `ForwardStore`'s live reads (`has`, `ForwardDao.isLive` / `deleteIfExpired`), `ForwardDao.deleteLongerThan`, or anything
  else the custody digest folds over:** READ ADR
  006, ADR 2026-10.7mqm, ADR 2026-10.mqzv, ADR 2026-11.bmks and
  the "Bounds" and "A bounded custody quota must be *convergent*" sections of `.agents/context/store-and-forward.md`.
  Below the row cap every bound is the same on every node: a full sender, group or room bucket keeps its newest-N by the
  frame-global `(sentAt, id)` on every origin, `ORIGIN_SELF` included (bc4ba0a5), and the global cap takes one row at a
  time from the largest sender bucket (7mqm: five free identities used to wipe every honest frame; don't make the
  room or group trim fair, shipped builds and knit-ios keep newest-N there), within the tied buckets by spread
  descending, then the oldest (bmks: the one place custody reads per-node state, and stores at the cap may differ for
  good; a new key there needs a security pass, since a peer can read back from our digest whatever eviction reads); a group frame is carried only when its
  roster derives to its id and names its sender (7mqm), and `store` answers false for a frame its own write evicted,
  so nothing pulls its blob; a frame whose `signed` is longer than 60 KiB is refused first of all, and the sweep deletes
  such rows held from before the upgrade, the sweep's one live-set delete (mqzv: never a length filter on the live
  reads); expiry keys off `sentAt`, never `receivedAt` (cf0b6e00), which is per-node and
  feeds ordering and local rules alone (`ForwardStore.receivedAt`, ADR 2026-12.tv8z); the digest folds live ids only
  (daffbc82) and every decision site reads it through `current()` (3548c123), whose invariant is `current() == liveFingerprint`;
  custody holds only live rows (the session-set contract's §6, revision 95, #400): `has` reads false for an expired row the
  sweep has not reached, and storing its id deletes it in the same write, then tells the digest and the carry ledger the
  old copy left (`StoreDigest.add` is a no-op for an id it still lists). A
  per-node input in the carry gate, a quota trim or the fold — local receive time, origin, the block list, a contact, a
  sighting, a setting — is a digest no peer can match below the cap, and the cue plane re-attempts a reconcile on every cue for as long as it holds. The TTL
  and quota constants are convergence-critical: moving one is a mesh-wide change the iOS port must mirror, checked by
  `vectors/custody-v1.json` (`CustodyVectorTest`). Regression: `ForwardRepositoryTest`'s flood and exchange cases and its
  expired-unswept cases, `ForwardSyncTest.aLaterCopyUnderTheIdOfAnExpiredUnsweptRowIsStored`,
  `CustodyGroupGateTest`, `CustodyQuotaLabTest`, `MaliciousForkLabTest`'s custody cases, `CustodyHeadroomLabTest`.
- **When touching `InboundPipeline.canCarry`, `KeyExchange.want`, or anything else that decides whether a frame enters
  custody:** READ ADR 2026-09.bts9 (amending ADR 010). The carry gate is a pinned sender and a frame signature that
  verifies — authenticated, never decrypted — and nothing per-node: the block list is a delivery-path input, so a
  blocker carries, re-serves and accounts a blocked sender's frames and drops them only on delivery (e7528cb7). A
  blocked person's photo is never their face (ADR 2026-11.nsbf: no pull, no adoption, no acceptance of their push), but
  custody still carries and may fetch it as a carried attachment.
  What a block hides stays hidden (ADR 2026-09.bts9 and its 2026-12-18 amendment).
  The group gate (ADR 2026-10.7mqm) is custody's,
  in `ForwardRepository.store`, not this gate's: `canCarry` is also `ScopeSync.acceptClaimed`'s delivery gate, and our
  own frames skip it.
- **When touching `ForwardSync.onAck` / `onSeen`'s `acked` tombstones, a cleartext receipt's purge, or the order a DM
  and its receipt can arrive in:** READ ADR 2026-09.adpz and the DM paragraph of
  `.agents/context/store-and-forward.md`. A sealed receipt purges nothing (a carrier cannot read it; both age out on
  the frame-global TTL). A cleartext one purges the carried DM mesh-wide only when it comes from the DM's
  `recipientId`, and one that lands *before* its DM is remembered as `(ackId, acker)` for the tombstone's 24 h so
  `onSeen` refuses the DM when it arrives (2efea24a, #100) — custody must never depend on arrival order.
- **When touching `ForwardSync.onSeen`'s keep-first rule as it meets a re-seal, or `MeshManager.reseal` /
  `resealAndFlood`'s hand-off to `ScopeSync.onReseal`:** READ ADR 2026-10.dmgw and `.agents/context/spool.md`'s re-seal
  entry (spec C-4.4-19, C-9.6-5). Custody's first-bytes rule does not move: a re-seal reaches a relay-only peer as a held
  re-seal on the spool plane, never as a custody row or a mesh digest input.
- **When touching custody of our own frames — `MeshManager.verifierBundle`, the self branch of `verifyInbound`, where
  an own frame is custodied relative to its flood, or `ForwardStore.carriedAttachments`' self rows:** READ the
  "Custody carries our own frames too" section of `.agents/context/store-and-forward.md`. A self frame is verified
  against our own bundle (a node never pins its own key) so a custody wipe re-converges by re-carrying our sends
  (2cdf2332), and an own frame is custodied *before* it floods, or a link raised between the two misses both until the
  60 s re-offer (85baeeb9, #141; `LabCustodyGate` stages it). Our own `profile` never pins.
- **When touching `ForwardSync.onDigest`'s serve order, `PendingInbound` (`MAX_PER_SENDER`, `MAX_FRAMES`, `MAX_BYTES`,
  `HOLD_TTL_MS`), or which delivered frames are custodied (a profile served by `KeyExchange`, a frame delivered off a
  key request):** READ ADR 2026-09.9xuu and ADR 2026-09.7bu7, then the `KeyExchange` and `PendingInbound` sections of
  `.agents/context/store-and-forward.md`. A digest serves a sender's profile ahead of their chat, and the park holds a
  whole custody quota per sender (200) under a 512-frame / 4 MiB global bound, so a stranger's backlog converges when
  the key lands instead of after the ten-minute seen window (aeba5382). A profile is custodied wherever it is
  delivered — flooded, served or fetched (910f469b) — or the digests disagree for a `SeenSet` window after every key
  request. Reopening dropped ids on key arrival was tried and cannot work on Bluetooth: `LinkCrossings` will not write
  the same frame to one link twice inside the window. Lab: `StrangerBacklogLabTest`, `KeyExchangeLabTest`.
- **When touching which peers `ForwardSync.onDigest` serves (its `outgoing` filter), or anything that would withhold
  a carried frame from a peer whose digest lacks it:** READ ADR 2026-10.hr9f (amending ADR 006's convergence rule in
  practice). A digest reply serves every live frame the peer lacks — a DM, a room post and a group's frame alike, to a
  member or not, and to its own author (the wipe). The member-only group serve it replaced kept a non-member's sender
  bucket short of the members', so it held what their quotas had evicted and re-served it at every exchange
  (#176, #235). The roster still decides what custody stores (the group gate) and whether a carrier holds back a picture's
  pull (`CarrierPullPolicy`, ADR 2026-10.g24x), never who is served. knit-ios owes the companion change
  (`CustodySync.missing`'s roster check). Lab: `CustodyQuotaLabTest`'s
  `aNonMemberBackFilledAGroupDropsTheDmTheMembersEvicted`; unit: `ForwardSyncTest`'s
  `aNonMemberThatLacksAGroupFrameIsServedIt`.
- **When touching how often a digest is written to a link (`FramedLink.sendDigest` / `writePendingDigest`,
  `digestsReplaced`), `ForwardSync`'s 60 s re-offer, or what a link carries ahead of a back-fill:** READ ADR
  2026-09.tjfb. A link holds at most one custody digest waiting to be written; a newer one replaces it (11b91371). The
  slot is `FramedLink`'s, which is the Bluetooth plane's file (`.agents/context/bluetooth.md`): a change there owes
  `bluetooth-reviewer`. The residue is the Bluetooth stack's own socket buffer, which the slot cannot reach.
- **When touching `DigestTracker`, the identical-digest skip, or what a Wi-Fi Aware cue asks custody for:** READ
  `docs/DIGEST_PULL_REATTACH.md` (Part A) and the sync-gate entry of `.agents/context/wifi-aware.md`. The cue plane
  brings up a scarce data path only when two peers' digests differ, so every divergence this file guards against costs
  a reconcile that moves nothing; the NAN gates around it (`digestSyncWanted`, `bulkSyncWanted`, the initiator hold)
  are the Wi-Fi Aware plane's.
- **When touching the Nearby room's flood bounds — `IngressBudget`, `MessageRepository.sweepRetention`'s room cap,
  `roomMaxPerStranger`:** READ ADR 2026-09.vybk. A room post is metered per link in `MeshRouter`, ahead of the verify,
  custody and the moderator; a refused frame is not marked seen, so custody re-offers it through the same meter later
  — a delay, never a veto, and the carried sets still converge. Strangers-first eviction is the room's *message
  retention*, a local presentation bound; custody's per-sender quota and its frame-global order are untouched, and
  must stay so.

- **When touching `CarryLedger` (holders, `spread`, the not-kept memo), `CustodyProgress`, `ReceivedDigest.proven` /
  `InboundFrame.proven` / `.link`, `MeshTransport.linkToken` / `carrier` / `carries`, `ForwardSync.onSeen`'s `fromProven`,
  or what `ForwardSync.onDigest` holds back from a proven peer:** READ the custody-carry-policy contract
  (`~/source/knit-pair/orders/custody-carry-policy/contract.md` §3, §5, §6; its ADR is still owed, a draft until then).
  Only a proven link (both ends carry the link proof, sealed, or a contact's direct link) feeds the ledger or has a memo:
  an unproven digest is answered in full and leaves nothing behind, and an unproven arrival is never a frame's source, or
  a link claiming another node's id could mark that node's mail not kept or push the real peers out of the 64-peer
  table. A frame addressed to the peer is never pending or marked. A release is pending on the plane and link that
  carried it (`MeshTransport.carrier`, Bluetooth first) and ends with that link (never on Wi-Fi Aware, whose every
  exchange is a new path), or after `NOT_KEPT_LAPSE_MS`; a digest judges it only `CarryLedger.judgeAfterMs` after release
  (`JUDGE_AFTER_BLUETOOTH_MS`, 20 s, and `JUDGE_AFTER_FAST_MS`, 5 s for Aware and a direct link). A direct-link digest
  is additive. Only the global cap's choice of row reads `spread`; the event side runs under the repository's mutex and
  never suspends, and the ledger asks the transport's links (`MeshTransport.carries`) with its own lock released. Unit: `CarryLedgerTest`,
  `ForwardSyncTest`'s direct-link and proven-digest cases; lab: `DirectLinkPushLabTest`.
- **When touching how a digest is answered — `ForwardSync.onDigest` / `serveDue` / `onDrained` / `nextDueAt` /
  `readRosters`, `CustodyPace` / `RoundPlan` / `ROUND_CHECK_MS` / `SIGNAL_FALLBACK_MS`, `ForwardSync.CUSTODY_RETRY_MS`,
  `LinkCarrier.outbound` / `LinkOutbound` / `MeshTransport.outboundDrained` as custody reads them, `IndexedFrame` /
  `ForwardStore.liveIndex` / `ForwardDao.liveIndex`, `CarryLedger.noteRoster`, `MeshManager.serveCustodyRounds` /
  `serveCustodyRoundsPeriodically`, `LabLimits.custodyPace` — or the 60 s re-offer's back-off (`ForwardSync.reoffer` /
  `REOFFER_MS` / `REOFFER_MAX_MS`, `MeshManager.reofferToNeighbors`' `force`, `LabNode.reoffer` / `tick`):** READ the
  custody-carry-policy contract §1, §2 (revisions 13 to 16, release on drain) and §7 (ADR 2026-11.bmks and its
  release-on-drain amendment, a draft until accepted). One answer per peer, cut in rounds from custody's index (never a
  decode of every row), tiers profiles → addressed to the peer → its groups by the frame's own roster (read once at store
  time, ≤ 8 members) → the rest; the carrying plane's budget (Bluetooth's whenever Bluetooth holds the peer), first pick
  always, stop never skip. No clock paces an answer: the first round goes at the digest, each next one as soon as the
  carrying link holds under one round unwritten (`LinkOutbound.unwritten`, the plane's count with its estimate of the
  buffer below), looked for on the link's drain signal, at its estimate's time (capped at `SIGNAL_FALLBACK_MS`), or every
  `ROUND_CHECK_MS` while a file holds the answer or nothing holds the peer; a look reads every link before the store and
  the index once. A link that can't say (`outbound` null) gets the first round of each digest only; a newer digest cuts
  no round of its own. While a file moves on the link (`LinkOutbound.fileMoving`, stalls excluded), a round carries tier 2
  and its keys only. Endings (no radio or no view, 120 s after the latest digest) are judged at every look before the
  link's count. A round's credit (and, for a proven answer, its pending in the memo, and its release's written stamp) comes
  at the first look that finds its own link (token and plane) under a round, if that link still carries the peer; dropped
  when the link ends or 120 s after its cut, and it outlives its answer. A failed round retries after `CUSTODY_RETRY_MS`.
  Every set an answer keeps is trimmed to custody's live ids each round; a release is forgotten at the first digest
  `JUDGE_AFTER_MS` after it was written (revision 7), and then the digest and the memo decide. An unproven digest never
  overwrites a proven answer, and a round leaves pending and a credit only over a link that proved the peer
  (`LinkCarrier.proven`, `MeshTransport.linkProven`); a round with no carrier records nothing. A key goes ahead once per
  answer, charged to its round. The tick's custody digest backs off 60 → 600 s while offers draw nothing, a frame kept
  off the peer's link resets it, the link-up offer is never held, and only the digest is held. The lab's pipes report
  what they hold (`LabTransport.carrier`), so the lab runs this rule; a scenario that moves the clock drives
  `serveCustodyRounds`. Unit: `ForwardSyncTest`'s round, drain, estimate, file, tier and re-offer cases,
  `CustodyConstantsTest`, `MeshManagerTest`'s serve-loop and collector cases.
- **When touching what a contact's direct Internet link does to blobs or custody — `MeshTransport.radioLinked` /
  `pairView` / `fileRidesInternet` / `PairView`, `ReceivedDigest.via` / `ReceivedFile.via`, `ForwardSync.onDigest`'s
  `via` / `ForwardSync.linked` / `CarryLedger` / `MeshManager.onDirectLinkUp` (`DirectLinkTransport`'s `onLinkUp`), `BlobExchange.reachingFor` / `Rank.Internet` / `Tier.Internet` /
  `Candidate.radio`, or which set `CarrierPullPolicy`, `confirmHeld`, `canAskHolder` and `watchIncomingFiles` read:**
  READ ADR 2026-10.a5yj's custody-and-blobs amendment and `docs/DIRECT_LINKS.md` §7. A link is a link to send
  on, never a radio: everything that meant *near* reads the radio set. A digest is answered by the plane it crossed,
  through that link's view (none: nothing); a frame pushed that the peer's next digest still lacks is not pushed
  again until its mark lapses (the seen window) or the peer links again, and the key serve covers only what still goes
  out (the 2026-10-29 amendment, #235: never keyed on unchanged digests, which the receiver's own frames move). A link's peer is asked last and only for blobs its
  link carries, and its ask for one the link does not carry is neither served nor echoed (`BlobEvent.LinkRefused`); its
  copy never parks behind a radio feed. Its delivery is proof of a hold as a radio's is (`DeliveryPlane.provesHold`,
  the owner's call of 2026-10-27): a file off it is written under `DeliveryPlane.DirectLink` and noted in the arrival
  memo, and it is sent a proof query for the hashes its link carries, whose answer proves; and a live link is the §9.5
  deferral's sighting (`AttachmentDeferPolicy`'s `directLinked`), read live, so a photo to it waits for that proof and
  goes up the round after the link goes. Unit: `ForwardSyncTest`'s
  direct-link cases, `BlobHolderQueryTest`'s direct-link cases, `BlobRepositoryTest`'s plane rule; lab:
  `DirectLinkLabTest`, `DirectLinkPushLabTest` (a push the peer did not keep, once per link-up), attachment cases owed.
- **When touching what a free direct link beside a radio does to an ask or a serve — `Candidate.linkRides` /
  `linkMay` (`BlobExchange.besideRadio`), `BlobExchange.ridesLink` / `linkComing`, `graceFor` / the blind first ask's link
  wait, `BlobExchange.fastHeld` / `MeshManager.attachmentFastHeld`, or what `MeshTransport.freeLinkMay` /
  `freeLinkComing` feeds:** READ ADR
  2026-10.a5yj's beside-a-radio amendment (#236) and `docs/DIRECT_LINKS.md` L-7-11; the link plane's side is
  `.agents/context/direct-links.md`. A free link beside a radio carries only a blob addressed to both ends, so its
  peer's copy rides the link — a fast route, never parked — only for a hash its view admits, read per want and per ask
  (`PairView.admitsBlob`), never per peer: for any other the copy rides the radio and its budget. A holder a radio links
  that may raise a free link for a large copy (`freeLinkMay`, as far as the asker can tell) gets the composite's 10 s link
  wait on its grace, as a Wi-Fi Aware arm does, or a carrier asked past it sends a second copy (#79's shape). Only a want
  held for a fast route (`Want.fastHeld`) may call for such a link from the receiving end. A fast-only ask rides the
  radio, so it can beat the holder's publish of the link it counts on: `BlobExchange.linkComing`
  (`MeshTransport.freeLinkComing`, the links' own `freeLinkTo`, never `bulkUnderWay`) lets it through `refusesFastOnly`, and
  the composite's raised-link wait carries the copy (#295, 2026-11-05 in that amendment). Unit: `BlobExchangeTest`'s
  free-link cases, `BlobHolderQueryTest.aCarrierWhoseFreeLinkRefusesTheBlobRidesTheRadioAndParksBehindItsFeed`; lab:
  `LinkBesideRadioLabTest`, which holds the holder's handshake (`LabHelloGate`).

## Adding an entry

A new decision about blob exchange or custody gets a bullet here — the symbols that trigger it, the ADR, and the
invariant in a sentence or two — never a bullet in `AGENTS.md`. A symbol listed nowhere is not exempt: `BlobExchange`'s
KDoc and its inner classes' record most of the incidents that shaped them, and `ForwardRepository`'s constants say
which ones are convergence-critical.
