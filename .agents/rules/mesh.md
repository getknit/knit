# Mesh invariants

Never-break rules for anything under `mesh/`, `protocol/`, or `data/` custody. The operational detail
behind each lives in `context/mesh-transport.md`, `context/wire-format.md`, and
`context/store-and-forward.md`.

## Keep each radio behind `MeshTransport`

- Nothing outside `mesh/wifiaware/` may import `android.net.wifi.aware.*`. `ConnectivityManager` /
  `NetworkRequest` / `NetworkCapabilities` have exactly two importers: `mesh/wifiaware/` for the NAN data
  path (and its passive `TRANSPORT_WIFI` watch behind `NanInitiatorPolicy`, ADR 2026-09.m8kc — a
  `registerNetworkCallback`, never a request), and `net/AndroidInternetGate.kt`, the validated-Internet seam (ADR: link previews) that answers "is
  the *default* network a route to the Internet right now" and hands that `Network` out for a fetch to bind
  to. Its one wider door is a direct link's beside a radio alone (ADR 2026-10.a5yj's 2026-11-26 amendment,
  `docs/DIRECT_LINKS.md` L-4-4): `lanNetwork` / `leaseLan` hand out a Wi-Fi or Ethernet network the phone is on, validated
  or not, default or not — none while the person's VPN is the default — **requested** for one socket's life and
  released on its close: the gate's only request. `currentNetwork`, `isOnline`, `online` and `routeKind` stay validated-only, so
  no fetch, spool, model download or TURN probe ever gets that network. Nothing may call `bindProcessToNetwork`: it is process-global and would move the mesh sockets onto the
  default network.
- Nothing outside `mesh/bluetooth/` may import `android.bluetooth.*` (the Meshtastic GATT client lives at
  `mesh/bluetooth/meshtastic/MeshtasticGatt` under that boundary; its pure session/codec sit in `mesh/lora/`,
  which imports no Android at all — ADR 038; the watch status server is `mesh/bluetooth/wear/WearStatusServer`, its
  pure snapshot `mesh/wear/`, ADR 2026-09.wetm). The rule is :app's: the `:wear` module is its own boundary.
- Nothing outside `mesh/spool/OkHttpSpoolDialer.kt`, `linkpreview/OkHttpPreviewFetcher.kt` and
  `mesh/spool/OkHttpTicketIssuer.kt` may import `okhttp3.*` (detekt's `ForbiddenImport` enforces it). Each sits
  behind a pure seam — `SpoolLink`/`SpoolSocket` for the Internet plane's socket, `PreviewFetcher` for the
  link-preview fetch, `TicketIssuer` for the ticket key swap (ADR 2026-10.3sk7) — for the same reason the radios
  sit behind `MeshTransport`: everything protocol- or policy-shaped above it (`SpoolConnection`, `ScopeSync`,
  `LinkPreviewService`, `TicketRefresher`) stays pure and runs against an in-process fake in unit tests. The preview
  fetcher additionally binds every socket and DNS lookup to the `Network` the gate handed it, so preview bytes can
  never ride the Wi-Fi Aware NDI, and refuses any address `PublicAddressPolicy` calls private on every hop. The
  ticket issuer binds the same way, follows no redirect (the customer key belongs to the origin it arrived with) and
  applies no address guard: its origin is one the person confirmed on the invite sheet, like the relay beside it.
- Everything above the transport talks only to the `MeshTransport` interface; `CompositeMeshTransport`
  runs every radio at once behind that seam (Bluetooth preferred, Wi-Fi Aware second, LoRa last), so
  orchestration (`MeshManager`/`MeshRouter`) is unchanged and another sibling transport drops in the same
  way — the LoRa plane (ADR 038) is a fast-plane-only child, `neighbors` always empty, that airs its own
  user's room posts through `fastFanout` and nothing DM-form at all: our own DMs, their ✓✓ and DM reactions leave
  it as compact pair-sealed unicasts `MeshManager` offers through `mesh/lora/LoraDirect.kt`'s `LoraDirectSink`,
  beside the signed copy and never instead of it (ADR 2026-10.x9fa, which deleted ADR 039's long-range fan-out
  seam; never widen `shouldFastFanout` for it, that is the NAN coordination plane). `MeshTransport.shortRange` (LoRa = false) tells the composite a sighting doesn't imply
  proximity, so it's excluded from the foreign-reachable union and from `shortRangeReachable`. The socket
  record codec (`mesh/link/LinkFraming`) is transport-neutral and shared by the NAN NDP socket and the BLE
  L2CAP socket. `MeshTransport.coveredByInternet` (ADR 2026-09.y5f3) is the third hint beside
  `suppressDataPath` and `onForeignReachable`: peers a connected spool recently heard from, so a plane with
  no data path keeps its compact DMs to them off the air. It is fed from spool presence only, forwarded to
  every child, and acted on by LoRa alone.
- After changing the `MeshTransport` interface, run `:app:testDebugUnitTest` — a test double
  (`RecordingTransport` in `MeshRouterTest`) implements that interface and won't be caught by
  `assembleDebug`. Same trap on `ForwardStore` (`FakeForwardStore`, `FakeCustody`) and `RatchetStore`.

## The Internet plane is a custody-plane sibling, not a third transport

`ScopeSync` (`mesh/spool/`, `docs/SPOOL_PROTOCOL.md`) sits beside `ForwardSync` under `MeshManager` —
deliberately **not** behind `MeshTransport`, whose seam is peer-addressed and radio-shaped while a scope
has no neighbors (ADR 019). It reaches the app through exactly two existing doors and adds no delivery
semantics of its own: `InboundPipeline.canCarry` authenticates a pulled frame, and
`MeshRouter.handleInbound` delivers it (dedup, custody, roster vetting, and the onward mesh relay come
free). Two invariants that are easy to break:

- **A spool is connected once it says hello, and only then** (`SpoolConnection.isReady`, ADR
  2026-09.vej5). `SpoolStatus.connected` — and everything downstream of it: `RelayFacts`, coverage,
  `planeFor`, `SpoolPresence` — means a completed hello on an open socket, never that a socket exists: a
  route that swallows the upgrade hands out a socket for the whole connect timeout. A dial nothing answered
  is the dialer's `unreachable` verdict (`failureReason`, no HTTP response), a socket that opened and never
  said hello is dropped through `abort(NO_HELLO)` like every other client-side close (ADR 2026-09.amzn),
  and both hold in `lastError` until a hello completes. A new validated default network
  (`InternetGate.routeChanges`) re-dials a worker with no live hello at once, with its backoff reset — but
  never inside a spool's `Retry-After`, which is the spool's ask about its own load. With **no** validated
  route (`InternetGate.isOnline`, the `online` seam) a worker does not dial at all and keeps the last real
  verdict — the relay row already says the phone is offline — and a relay that stays unreached backs off
  past the minute to fifteen (`SpoolBackoffPolicy`, ADR 2026-09.wa79).
- **A heal round runs when something changed, and every scope once a minute** (ADR 2026-09.wa79). The
  scope table is re-derived on its inputs' events — a DM session confirmed, replaced or forgotten
  (`RatchetSessions.rootChanges`), a pair peer named, evicted, lapsed or pinned (`IntroSync.onPairsChanged`),
  a group root minted or adopted, a commons joined or left, the relay list edited — through
  `ScopeSync.onScopeTableChanged`, with a 60 s poll under the calendar-only transitions (a drain window or
  a pair grace lapsing, a swept root; ADR 2026-09.dcah); `reconcile` wakes a worker only when that table
  differs — in its ids, or in a kept scope's push set (retiring, the pending reset it takes; ADR 2026-10.j67x). A scope is healed when its spool digest *moved*, it took a delivery or a direct push, or local
  custody changed (every scope), else on the 60 s tick — one custody read per round, shared by every due
  scope. `republishPresence` stays first in every round because the tick is what lets a stamp lapse. A
  pushed-whole, fetched or dead attachment is settled for the connection and asked about again only on a
  timed round ten minutes on (or a new session); one still in flight re-marks its scope every 15 s. Don't
  add a wake that carries no change, and don't add a table hook that fires on an unchanged input — the
  before/after view compare in `RatchetSessions` and the `lastPairs` diff in `IntroSync` are the gate.
  Two things the event-driven table exposed: `ScopeStatus.converged` is false until the spool has answered
  an anchor (two absent digests are not agreement), and `MeshRouter` never counts a `spool:` source toward
  overhear suppression — neither a duplicate (the echo of our own push lands inside the relay jitter now)
  nor the first copy that seeds a pending relay's `heardFrom` (#84): a spool copy says nothing about what a
  radio neighbour heard.
- **Only frames matching the scope frame-set rule may be sealed into a scope, in *both* directions**
  (`ScopeFrames.eligibleFor`, spec §4.4) — a scope is not a general-purpose upload channel. The group
  half has two traps: a `groupleave` carries its group id in the **payload** (never in
  `RelayEnvelope.group`), and the sender is vetted against the **founding** roster (members ∪ departed),
  because a leaver is already departed when its own leave frame is evaluated. A cleartext `profile` rides
  **both** forms (ADR 022) and is the exception to the addressing pattern: it names no recipient and no
  group, so the DM half matches it on sender alone and the group half rests wholly on the founding roster.
  Do not "tighten" that back to a recipient match — it is the only carrier of the prekey, and without it a
  peer off the radios can never bootstrap or repair a DM session, nor receive group sender-key seeds. A retiring
  scope is pulled and never pushed into, with one exception (C-3.1-5, ADR 2026-10.j67x): the scope our own
  unanswered reset replaced takes that reset (`ScopeFrames.mayRefill`), since its peer is still on it. A session-set peer's scopes are
  never retiring and take every own frame, older flagged inits included, under a per-relay copy count (`SpoolCopies`; the
  session-set contract §11).
- **A cast is the plane's one unstored lane, and it has its own set** (`ScopeSync.cast` / `handleCast`,
  `docs/VOICE_CALLS.md` §2.7). It carries a walkie's `talk` frame and nothing else (`ScopeFrames.castEligible`), sealed
  as a third object class (`ScopeCrypto.sealCast`, version `0x04`) so it never opens as a blob or a chunk. It enters
  through the same two doors (`canCarry`, then `deliver` with `ttl = 0`), and is never claimed, accounted,
  quarantined or folded. Never send one through `request()` or under the round lock: it has no `q`, and a chunk that
  waits is lost anyway.
- **A *pulled* blob that fails validation is quarantined per (spool, scope), never merely dropped** (spec
  C-9.3-1). Spools are untrusted storage: a garbage blob folds into *their* digest and never ours, so
  without the invalid set the two digests diverge forever and the client re-pulls it on every heal round.
  The rule is deliberately narrower than "any blob": an unsolicited `event` that fails is released and
  dropped, because an id we never pulled cannot drive that loop, and letting the spool write into a
  bounded set by sending garbage is how it evicts the entries that matter — if the spool really holds
  the id, the next listing names it and the pull path quarantines it (ADR 025, ADR 2026-09.amzn).
- **A blob that bridged but that custody did not keep is *accounted*, not re-pulled** (spec §9.6, ADR 062)
  — the same divergence through the one door §9.3 does not cover, since these blobs are valid and die at
  the custody store's dead-on-arrival guard. The scope TTL (48 h) outlives mesh custody (24 h) on purpose,
  so this band is half the retention window, not an edge case. Three traps: decide it by asking the store
  (`!store.has(id)`), never by re-deriving the custody TTL rule here; never fold an id that is accounted
  **and** held, since an XOR fold would cancel it out; and prune the set to the spool's listing. The set
  must outlive a connection — `accepted` is the per-connection race guard and still clears on reconnect,
  which is what lets a custody wipe re-converge by the ordinary route.
- **Attachments are a second object class, deliberately outside the scope digest**
  (`ScopeAttachments`, spec §4.5/§6.5/§9.5). Presence is discovered by asking (`ahave`), never by
  anti-entropy, because the quota is in *bytes* and a byte budget cannot be identical on every node —
  folding it in would make two spools with different budgets diverge forever. Two more traps: the
  attachment id is **keyed** (`HKDF(nonceKey, …)`), since the plain hash rides the mesh in cleartext
  and would otherwise let a spool confirm a frame belongs to a scope; and a client must **never** send
  an attachment record to a spool that omitted the three HELLO limits — an unknown record is skipped
  without an answer, stranding that `q` until the request timeout.
- **The attachment push-half deferral is a delay, never a veto** (`AttachmentDeferPolicy`, spec §9.5,
  ADR 021, amended by ADR 2026-09.xmte and ADR 2026-09.p7j8). Bytes wait while the radios are still
  carrying them, and only attachments — gating *frames* would make the scope digest a function of local
  mesh state and it would never converge again. Two rules keep a deferral from becoming a stranded image:
  it must **re-open by itself** when the evidence lapses (which is why the expiring
  `MeshTransport.reachable` sighting is half the rule and the never-expiring delivery tick cannot be the
  whole of it — a frame can be acked while its bytes were never pulled), and it must **end before the
  frame leaves custody**, since an attachment stops being nameable once `ScopeAttachments.references` no
  longer sees its frame. The evidence half has one shape with three traps. It must name a **short-range
  plane** (`attachmentCarriedByRadio`, not the bare tick — a spool receipt would defer on the very plane
  the push feeds, and a board carries a frame and never a blob). It is read from **either end** of the DM
  — our send they acked over a radio, or their send that reached us over one — or a recipient re-uploads
  every photo BLE just handed it. And a **missing** ack is only evidence once one could have arrived, so
  `ACK_GRACE_MS` covers the round `onCustodyChanged` runs on the send itself; `authoredHere` gates that
  grace and nothing else. Group scopes never defer: the sealed group tick flips on the *first* member's
  receipt, so it can never mean "everyone holds it".
- **A profile has two propagation paths and they order on one number.** The cleartext `profile` frame
  is first contact only (it is self-certifying — the node id IS the hash of the `pubKey` in its own
  payload — so it can never be encrypted); presentation updates to an established contact ride
  `CTL_PROFILE` sealed inside v2 chat, which is what makes them cross the Internet plane. Both writers
  gate on the sender's **profile version** (`ProfilePayload.version`, the same value the cleartext
  frame puts in its envelope `sentAt`, stored as `PeerEntity.updatedAt`) — never on the carrying
  frame's own `sentAt`, or a re-sent ctl outranks a genuinely newer profile. Both writers bound that
  number to `now + Protocol.MAX_FUTURE_SKEW_MS` before it becomes a watermark (`InboundPipeline.clampFuture`,
  ADR 2026-09.gdhp) — the peer picks it, and stored raw one far-future value freezes their row for good.
  The same clamp covers every other sender-supplied last-writer-wins clock the pipeline keeps: a reaction's
  stamp, a group's name and photo clocks, a member's leave and rejoin. Never on the envelope itself (the era
  gate, ack ids and signatures need the raw `sentAt`). The sealed path never
  touches the pinned key, the prekey, the device tag or the capabilities, and never inserts a peer row.
  **A presentation field rides all three profile layouts together** — `ProfileContent`, `ProfilePayload`
  and the compact `ProfileV2` — or the next sealed update silently reverts it (the `openToChat` precedent in
  `docs/WIRE_COMPAT.md`); and it is not a status notice unless `peerPresentationNotices` is taught it. The exception is
  a **sealed-only** field (the badges, the MeshCore board's `meshcoreKey`): never on `ProfileContent`, and never named by
  the cleartext writer, or a cleartext profile reverts it.
- **A pair scope is the DM rule with a different secret, and it is temporary** (`ScopeRegistry.pairs`,
  spec §3.5, ADR 042). It is derived from `ScopeCrypto.pairSecret` — the one identity-keyed scope input —
  and named only while `IntroSync` holds the peer pending or in its 48 h grace. Never widen its frame
  set beyond `eligibleForDm`, never derive it from anything a card holder or a node-id holder could
  compute, and never keep it subscribed past the grace: its id is stable per pair, so its subscription
  window is the whole bound on spool-side linkability. Intro-store writes stay outside the ratchet
  mutex (they run post-commit, in `InboundPipeline`'s `onPeerFrameOpened`/`onProfilePinned` hooks); if one
  ever moves into the ratchet commit it goes through `SessionTransactor`.
- **A scope's convergence state says nothing about its peer** (`ScopeStatus.peerSeenAt`, ADR
  2026-09.2ajk). A scope is derived from the pairwise ratchet root, so it stays subscribed, connected and
  `converged` while its peer sits switched off for a month — every field on `ScopeStatus` but this one is
  a statement about the **spool**. Anything that wants to say a peer is *there* reads `peerSeenAt`, which
  `notePeerPresence` stamps only for a bridged frame whose author is the scope's own `peerId` and which
  passes `mesh/FramePresence.kt`'s `isPresenceEvidence` — the spool's 48 h retention means a client pulls
  old frames as a matter of course, so without the age rule one backlog pull resurrects its author. It is
  presence bookkeeping and **never** a delivery gate: a frame that fails it still bridges. Since ADR
  2026-09.y5f3 it is also a **mesh input**: `ScopeSync.presentPeers` / `onPresenceChanged` (one function,
  `mesh/spool/SpoolPresence.kt`, read at `SPOOL_COVER_MS` = 15 min by the mesh and at `PRESENCE_LINGER_MS`
  by the presence dot) feeds `MeshTransport.coveredByInternet` — the LoRa plane's second cover, a
  **cover hint and never an election input** (the ADR 044 election reads `suppressDataPath`'s link set;
  never reuse `linkedPeers` for this) — and `AckSync`'s spool route. The stamp now precedes `deliver`
  on purpose (the receipt answering the revealing DM is originated inside it), and is still not a gate.
- **Three pushes are not sourced from custody, and all are accounted.** The direct push (`ScopeSync.pushDirect`,
  spec §9.4 C-9.4-3, ADR 2026-09.y5f3) carries exactly one frame class — a room post's **signed**
  `relay = false` delivery tick at its ride deadline (`ScopeCrypto.seal` takes the 64-byte signature, so
  ADR 059's unsigned form cannot ride here) — through the same §4.4 rule, the outward dead-on-arrival
  guard and the size bound as a round's push, and then writes the §9.6 accounted set and folds the anchor
  exactly as `reanchor` would. Skip the accounting and the pusher's next round pulls its own tick back
  into custody and onto the radios — the cost the push exists to avoid. It takes the worker's `round`
  mutex, which `heal` also holds; nothing on the inbound path may push, or that is a deadlock. The other is our own
  `pqkeys` wrapper (ADR 2026-11.d97g, spec C-4.4-15 to C-4.4-17, `SpoolPqKeys`): one persisted re-wrap of the
  published frame, folded into each eligible DM or pair scope's held set as if custodied, pushed by the ordinary heal
  loop, and accounted at each push so a replaced wrapper is never pulled back. Never push the published `pqkeys` frame
  itself (C-9.2-1 and the tombstones refuse it within the week), and never another member's. The third is our own
  re-seal of a DM (`ScopeSync.onReseal`, spec C-4.4-19, the relay-reroot contract §3): custody keeps the original's bytes
  under the id, so the newest re-seal is held in `ScopeSync` (never a worker), folded as held into the peer's live DM
  scope its sealing root derives (never the table's live scope at hand-off; toward a set peer, every scope of the peer
  while the session it was sealed under is held, `ResealHold.retainSessions`) until `sentAt + ttlMs`, the root moving on,
  or the DM's row being ticked or deleted, pushed by the heal loop and accounted at each push. A seal is keyed by the
  frame's bytes, never its id alone, and a pulled copy whose id custody holds under other bytes is accounted (C-9.6-1).
- **One frame id, one set of bytes.** A node's own profile is signed from live settings
  (`currentProfileEnvelope`), and its id keys on the publish stamp — so a second signing of the same stamp
  while a settings write is still landing is a *variant*: same id, different `signed`, a second blob at
  the spool that neither side's custody can ever fold, and a scope digest that never converges. The
  mesh-in-a-box lab caught the LoRa beacon doing exactly that. `MeshManager.ownProfile()` is the one
  source now — the custodied row for the current stamp when there is one, a fresh signing that is
  custodied at once otherwise — and every plane, reflood and first-contact push reads it. Don't sign a
  profile anywhere else. The signing and every write of the stamp or the version sit under one
  `profileLock` (ADR 2026-09.qztx): the settings are read one key at a time, so a signer that overlaps an
  edit reads the new stamp with the old version and custodies *that* — the edit's own bytes then lose the
  `INSERT … IGNORE` while the flood has already carried them (both CI runners hit it, 2026-09-16). A new
  caller that wants the bytes reads `ownProfile()`; one that wants a fresh stamp goes through
  `broadcastProfile()` / `republishProfile()`; nothing writes `profilePublishedAt` or `profileVersion`
  outside them, and the stamp is `nextPublishStamp()` — strictly past the last, so two edits in one tick
  are two frames. The watcher that mints on an edit (`watchProfileChanges`) has **no** `drop(1)` and **no**
  `distinctUntilChanged`, only `conflate()`: every settings flow is a projection of one DataStore that re-emits
  on a write to any key, and a drop ahead of distinct made the second identical emission look like an edit (a
  fresh stamp on every launch), while distinct itself compared values as emitted, so an edit and its revert
  written during a publish folded into an equal value and were dropped, leaving the profile on the edit. Every
  value, the first after the seed, is judged as the settings stand when the watcher reaches it
  (`currentPresentation()`) against the frame we published under the current stamp (`publishedPresentsOtherThan`),
  and mints only when they differ. That publishes an edit made while the mesh was stopped, and a burst of edits queued
  behind the seed or a publish mints one frame, not one per write. The frame judged is the one kept byte for byte in
  settings (`SettingsStore.ownProfileFrame`, ADR 2026-11.khhj), **never** custody's row alone: custody's quotas evict
  our own frames like anyone's, and judging the row made every settings write after an eviction mint a version and
  seal it to every confirmed session (#335). `signOwnProfileLocked` keeps every frame it signs, and after an eviction
  re-stores the kept bytes rather than re-signing the stamp from settings that may have moved. The read never signs a
  missing frame: one signed there from edited settings would reuse the id peers already hold, so a stamp neither the
  kept frame nor custody holds counts as a change.
- **A blob is served only to a fresh ask, and never asked for while it is arriving** (`BlobExchange`, ADR
  2026-09.4tx5, superseding 2026-09.ywzn). Nothing is pushed to a peer that did not just ask: a neighbour
  that asked while we lacked the bytes is served on its next ask (its own 60 s tick), because the serving
  side cannot tell an asker that still lacks them from one whose copy is already arriving from somebody else
  — in a clique that push bought every recipient a copy per neighbour (#79). Whether bytes are on the way
  is a **read of the link**, never a set with a TTL here: `MeshTransport.arrivingFiles()` (a `FILE_HEADER`
  in, no `FILE_END` yet, off `FramedLink.rxKey` — and past it, in the transport's `LandingFiles`, which outlives
  the link, until the consumer of `incomingFiles` has taken it with `fileTaken`, #138) keeps `want` and the tick's
  re-ask quiet for that hash,
  and `fileInFlightTo(peer, key)` (queued or streaming, counted from the enqueue) refuses a second copy on
  a re-ask whatever the 45 s memo says. A transfer's length is the receiver's controller's, so no constant
  covers it. Don't add a `noteIncoming` memo or a wanter TTL back. The Bluetooth stack's buffer sits between
  those two reads (ADR 2026-10.nxfb, #121): the tick does not re-ask a peer while a file from it streams in
  (`fileArrivingFrom`, about the peer, not the hash), and `fileInFlightTo` also covers a file the link fed in
  full while it goes on feeding that peer — never a TTL after the feed ends. The progress ring the chat draws is the
  same read (`arrivingFiles()` maps each key to the bytes in and the header's declared `size`, ADR
  2026-10.y9qh): that size is the sender's label, never a bound or a stall timer.
- **A holder is asked only once it said so; a query is not an ask** (`BlobExchange`, ADR 2026-10.6e5t). A neighbour
  whose link carries `CAP_BLOB_HAVE` is queried (`blobhave`) and the best that answers HAVE is asked alone; one that
  brings nothing is queried once more, then the next is asked. `onHaveQuery` never serves, wants or stamps the
  memo; its HAVE is the serve predicate read through `BlobStore.servable` (never `fileFor`, which writes plaintext),
  its SENDING is `fileInFlightTo` or a *peek* at the memo, and its reads run link → `storing` → store. Neighbours
  that cannot answer keep ADR 2026-10.f7gg's round, never made one-by-one; a grace counts from the first look that
  finds the holder no longer streaming to us. Only a *dead* cycle backs off: every neighbour asked said NONE, or —
  from the third cycle in a row without a lead, in every build, `-PblobQuery=false` included — its blind asks brought
  nothing (#195); a blind ask is still made in every cycle that opens. **A pull-through carries a hop budget and a
  deadline** (ADR 2026-10.2drc): every `blobreq` says how deep it may still pull (`pull`, `PULL_BUDGET` from a want of
  our own, one less from each echo, absent read as a fetch only) and until when (`until`, a DM's custody window). An
  ask keeps a want alive only when it carries at least the want's own budget — never a local rule that guesses root
  from echo — and past the deadline nobody pulls or makes an echo. Any want that may pull asks a newcomer that lacks the
  blob at once, in the cycle it linked in. The
  puller's ask opens a due cycle before it marks the puller. A state the reader does not know is never HAVE —
  `PARTIAL` is reserved, and its serve will need a request-side gate (`BlobReqContent.end`), never the bit alone.
  Both types are unsigned and point-to-point: `FrameType.isUnsignedPointToPoint` keeps them out of presence
  evidence, the key path, custody and the flood (a copy marked for relay is refused by `verifyInbound`, counted as
  `POINT_TO_POINT_FLOODED`, and never relayed by `MeshRouter.scheduleRelay`); `DoorbellPolicy.UPKEEP` keeps them
  from ringing an iPhone. **Only the link says who sent one** (ADR 2026-11.264w): all five (`blobreq`, `blobhave`,
  `blobhas`, `blobprog`, `blobcancel`) are acted on only when they arrived on a link (`InboundFrame.onLink`, set by
  `FramedLink` alone) and their `senderId` is that link's id. A side-channel page, a hop-less fast frame, a LoRa
  packet or a spool pull names its sender in bytes anyone can write, so `verifyInbound` drops it, counted as
  `BLOB_CONTROL_NOT_FROM_LINK`, before anything reads it; the iOS port's `isFromItsLink` is the same gate. Never send
  one off a link or under an id other than our own.
- **A picture goes to its linked recipient first, one Bluetooth copy at a time** (ADR 2026-10.g24x). A carrier holds
  back the pull of a DM's attachment while the DM's recipient is a live neighbour, for at most
  `CarrierPullPolicy.DEFER_MS` from custody: a delay, never a veto. The tick's custody re-read ends it, and a
  recipient's own ask (`onRequest` → `want`) is never held back. A group's picture waits too, for a carrier outside the
  group while the author is linked to it (never a member's own copy); rooms never wait. A holder parks an ask
  whose copy would ride a 1M/2M Bluetooth link while another copy of that blob is fed live on one
  (`MeshTransport.fileFeed`, never `fileInFlightTo`, which outlives the feed). It answers SENDING with an ETA and
  serves the fastest parked ask when the feed ends, stalls or passes its deadline, all three measured from the
  receiver's `blobprog` reports (ADR 2026-10.nsr7). An ask whose own copy would end before every live feed goes beside
  them. Members go before carriers. An asker that moves on, or gets the blob elsewhere, withdraws its other asks with a
  `blobcancel`. Never park without a session to serve it, and never let a parked ask outlive a feed that is not live. Each
  link's pace is its own link's earned budget, not the feeders' weakest.
- **A cut attachment resumes from the bytes the receiver kept** (`PartialBlobs`, `FileIntake`, ADR
  2026-10.wtyc). A link closed mid-stream keeps an attachment's prefix; the ask names its length
  (`BlobReqContent.offset`), the holder streams the tail and echoes it (`FileHeaderWire.offset`), and the
  receiving link splices it onto a **copy** of the prefix. A kept prefix is never written to in place, the
  store is purged at every mesh start (plaintext at rest), and a whole-file stream never discards a longer
  prefix. `size` is the tail's — the whole is `offset + size`. A spliced file that fails its hash drops the
  prefix and is asked for from byte 0 at once; a whole file that fails leaves it. Every receive-side change
  goes through `FileIntake` under the link's lock; the serve memo stays as 4tx5 left it. A link resumes one key at
  most once per `FileIntake.RESUME_WINDOW_MS` (`BlobExchange.ROUND_MS`): a resume copies up to 8 MiB (#161).
- **The database says which attachments are missing; `BlobExchange`'s `fetching` set is a swept memo of it**
  (ADR 2026-09.ptv8). A `want` parked with no neighbor (a frame heard over the board alone) is reclaimed by
  the 30-min `FETCH_TTL_MS` sweep, and `onNeighborAdded` re-asks only from the memo — so
  `MeshManager.rewantMissingBlobs()` re-reads `messages.attachmentsNeedingFetch()` (+ the carrier-only custody
  hashes under budget) on every neighbor join and 60 s re-offer tick, not only at startup. Any new "what do
  we still need" path reads the database the same way; never make the memo the source. The re-ask itself is
  the tick's `onNeighborAdded` per linked neighbour (`want` is a no-op for a hash already in the set), and it
  is what moves a hop-by-hop pull since ADR 2026-09.4tx5 — gate it on `arrivingFiles()`, never remove it. The same re-read
  re-derives each want's fast-only flag (ADR 2026-10.js2p: declared over the user's Bluetooth download limit, not
  tapped — Wi-Fi Aware only), so a swept or restarted want never asks over Bluetooth on a stale flag or stays held on one.
  It reads custody before the rows (js2p's 2026-10-19 amendment): custody's read loads a room post's declared size only
  while no row names the hash, so read after the rows it lost a row written between them, and the post went plain.
  Before every read it takes `BlobExchange.rearmMark`, and a want of ours re-derived from every row since (a delivery,
  the tap) keeps its flag and deadline against that pass's apply (js2p's 2026-11-10 amendment, #291): "the latest want
  wins" is wrong for a pass whose reads predate the want. Order that by the exchange's sequence, never by a clock.
  A peer's photo is re-wanted the same way (ADR 2026-11.4ckq): every profile writer records the advertised hash on the
  row, and the re-arm wants each one not held, after the attachments, for a bounded set of peers and never in the last
  quarter of the want table. Its own person is asked alone while a radio links them, until a NONE, their link going or
  their push's serve-memo floor — never the 5 s grace, since their push may sit in the stack buffer — and the push stamps
  that memo. A refused photo keeps its verdict while a row advertises it, or every re-arm would fetch it again.
- **A contact's direct link is a link to send on, never a radio, for blobs and custody too** (ADR 2026-10.a5yj's
  custody-and-blobs amendment). Every blob and custody rule that means *near* — the carrier's pull deferral, a holder's
  rank and plane tier — reads the radio set (`MeshTransport.radioLinked`), never `neighbors`. Proof of a hold is not
  *near*: a file off a link, or a link peer's answer to the proof query, proves it as a radio's does
  (`DeliveryPlane.provesHold`, the owner's call of 2026-10-27), and the query goes to a link's peer only for the hashes
  its link carries. So the proof can spare the upload, a live link is the §9.5 deferral's sighting too
  (`AttachmentDeferPolicy`'s `directLinked`), read live and never stamped into the radio window, so it ends with the
  link. Anything answered to what crossed a link stays inside its rule (`MeshTransport.pairView`): a digest is
  answered by the plane it crossed (`ReceivedDigest.via`), never by which plane holds the peer at reply time, and a frame
  pushed over a link that the peer's next digest still lacks is not pushed again until the receiver's seen window passes
  or the peer links again (`CarryLedger`'s memo, the 2026-10-29 amendment, #235): the two ends' buckets for one sender differ
  for good, and a rule keyed on unchanged digests re-pushed the gap every round. A link's peer is
  queried and asked last, and only for blobs its link carries; its copy never parks behind a radio feed.
- **Group-root minting is damped; group-root adoption is not** (`GroupRootPolicy`, spec §3.2). Several
  members minting version 1 at once is normal and self-healing — `(version, minter)` collapses the
  lineages. Refusing to *adopt* a strictly-greater root is the failure mode: the device keeps gossiping
  a root everyone else ignores and never converges again. Bound outbound chatter (the per-(group,
  member) seed-send floor), never adoption.
- **The seed carries the founding roster, and a row it creates goes through `reconcileGroup`** (spec
  C-3.2-16, ADR 2026-09.mjaj). Every `CTL_GROUP_KEY` the one builder `MeshManager.groupKeyPayload` emits
  carries `GroupKeyPayload.group` — the roster half of the row (`toFoundingInfo`: id, members, departed,
  creator, name; never the photo, a blob that rides the group frames) — because a relay-only member's DM
  scope carries the seed while the roster rode only the group scope the seed's own root derives. A member
  holding no row (or holding the sender as departed) pins the group from the seed *before* the park
  decision (`InboundPipeline.pinRosterFromSeed`), through `reconcileGroup` and `vetRoster` like every other
  roster — never by a second door, never without the derivation check. Two traps: the seed is already
  custodied when the pin runs, so the first-sight custody replay must skip it (`replayExcept`) or the outer
  commit silently finds its chain consumed; and `PendingGroupKeys` is now the fallback for a roster-less
  (older-build) or refused seed, not the founding path — don't make a scenario wait on `groupSeedsHeld`.

## The DB transaction is taken BEFORE the ratchet mutex — always

Room over SQLCipher serves this app through a **single** connection, and every `mutex.withLock` block in
`RatchetSessions`/`GroupRatchetSessions` touches the store. So the two acquisitions must always happen in
one order: **transaction OUTER, mutex INNER**. Both facades enforce it themselves via the injected
`SessionTransactor` — take the lock through the private `locked { }` helper, never `mutex.withLock`
directly, and never add a store call under the lock by another route.

Get it backwards and the app deadlocks: the decrypt path (`db.withWriteTransaction { commitOpen(…) }`) holds
the connection and waits for the mutex, while a seal/sweep/export path holds the mutex and waits for the
connection. **Both parties are suspended coroutines, so a thread dump shows nothing** — no thread holds a
transaction, yet every later DB user blocks forever and the process ANRs on whatever reads the database
next. This wedged a lab device on the M4 smoke; `SessionTransactorOrderTest` is the regression, and it
fails loudly (a store call with no enclosing transaction) rather than hanging.

## Keep pure mesh logic Android-free

`MeshRouter`, `SeenSet`, `WireCodec`, `MeshMetrics`, `BlobExchange`, and `Conversations` have no Android
dependencies and are unit-tested with `FakeLoopTransport`/fakes. Keep them that way. `MeshRouter` relay
timing is driven by an injectable `jitter` lambda so tests use a fixed delay + virtual time.

## Forward `signed`/`sig` verbatim on relay — never re-encode them

The wire is layered CBOR of opaque `@ByteString` blobs (`WireEnvelope.signed`/`sig`,
`RelayEnvelope.payload`), **not** kotlinx sealed polymorphism, precisely so a relay rewrites only
`ttl`/`hops` (`WireEnvelope.relayed()`) and passes `signed`+`sig` through byte-for-byte. Decoding `signed`
to a `RelayEnvelope` and re-encoding it could legally reorder CBOR keys and break the originator's Ed25519
signature — the old "an old relay re-encodes and breaks the signature" bomb. Keep `RelayEnvelope.type` a
plain `String` too (an unknown future type must *decode and relay*, not throw).

## Wire changes are a coordinated break — additive only

**Read `docs/WIRE_COMPAT.md` before changing any wire type.** Changing `WireEnvelope`'s shape, the
`WireCodec` config, the signing input, the `SERVICE_NAME`, or removing/renaming a field/type is a
coordinated wire break; adding a nullable/defaulted field or a new `type` is additive. Structure detail:
`context/wire-format.md`.

## Custody carries for delivery, and agrees only below the row cap

**Below the row cap, anything the content digest is folded over must be bounded by a rule that's identical on every
node** (same key, same direction, same origins, same liveness). A sender, group or room bucket keeps its newest-N by the
**frame-global `(sentAt, id)`**. Admission, the TTLs, those trims and the fold apply on **every** origin (`ORIGIN_SELF`
included); fold **live** ids only; only a live row holds an id (`ForwardStore.has`), and storing the id replaces an
expired row the sweep has not reached in the same write (the session-set contract's §6, revision 95, #400), so a later
copy under a lapsed id lands alike whatever a node's sweep phase; refuse a frame past its frame-global expiry or past the
five-minute future window at store time; and carry a frame naming a group only when its members and departed derive to the group's id and its sender
is a member (the group gate, in `ForwardRepository.store`, never in `canCarry`, which is also the spool plane's delivery
gate). Every one of these reads the frame and the held set alone, so two stores under `maxRows` that hold the same
frames keep the same frames. Don't make the room or group trim fair: shipped builds and knit-ios keep newest-N there,
and a busy room at its quota would split old nodes from new ones for good.

**At the cap, stores may differ for good** (ADR 2026-11.bmks): delivery is the aim, not identical stores. The global
cap evicts one row at a time keyed on **(sender's live count desc, spread desc, `sentAt`, `id`)**: key 1 is ADR
2026-10.7mqm's largest bucket, so a flood of free identities still pays for the cap from its own buckets, and the
**spread** is the carry ledger's count of peers believed to hold the row (`CarryLedger`, fed by proven links only). The
cap's choice of row is the one place custody may read per-node state; admission, the quotas, the fold and the carry gate
may not. A new key in that order needs a security pass first: whatever eviction reads, a peer can read back from our
digest, which is why no contact, sighting or meeting is a key. A digest reply still owes the peer every live frame it
lacks, a group's to a non-member too (ADR 2026-10.hr9f), now in rounds released as the link drains and less the not-kept memo; a filter on who
is served would leave that peer holding what the others evicted.

A change to any of these regenerates `vectors/custody-v1.json` and is a paired change with knit-ios. This makes the **TTL
constants (`DEFAULT_TTL_MS`/`DEFAULT_BROADCAST_TTL_MS`) and the broadcast-chat classification convergence-critical —
treat changing them like a wire change.** Two nodes below the cap that disagree hold different live sets continuously
and churn the NDP cue plane forever. Full failure history + how to verify (`…debug.STORE`, `liveFingerprint` parity):
`context/store-and-forward.md`.

The one bound that is *not* identical on every node is the per-link `IngressBudget` on room posts in
`MeshRouter` (ADR 2026-09.vybk), and it is safe only because of where it sits: **before** `SeenSet.add`, custody and relay. A
refused frame is never marked seen, so the custody re-offer serves it again through the same meter — a
delay, never a veto — and the carried sets re-converge at the metered pace. Never move the meter past the
seen-set add (a refused frame would be deduped forever and the digests would diverge for good), never meter
a duplicate (a re-serve is evidence, not a cost), and never widen it to an addressed or sealed frame class
without the same reasoning: a DM's receipt and a group's seed converge through custody and must not be
throttled at the link.

**The block list is a presentation input and never a custody one** (ADR 010, ADR 2026-09.bts9), and neither is a
contact, a sighting or a meeting (ADR 2026-11.bmks). It is read on
the local delivery path only — `handleChat` and its siblings, the notification count, the DAO's read filters —
and for a blocked person's profile presentation and photo (`handleProfile`'s held presentation, the photo's pull,
adoption and push doors, `BlockListWatch`, ADR 2026-11.nsbf), and must never enter `InboundPipeline.canCarry`,
the forward store, the relay decision, or `KeyExchange.want`: a blocker that refuses the blocked sender's frames is re-served them every exchange and refuses
them every time, for the life of the block (work item #45). The same holds for any other per-node input — a setting, a
moderation verdict, a version — a local decision is a delivery gate (`docs/WIRE_COMPAT.md` rule 5). The one per-node
input custody takes is the carry ledger's spread, and only in the cap's choice of row (above).

## Inbound handlers must never throw

Decrypt/verify failures must never throw out of the inbound handler — `onDeliver` runs before the router
schedules the relay, so a throw would stop forwarding (`MeshManager.decryptAndDeliver`;
`verifyInbound` swallows failures and returns false so the router still relays). See
`context/e2e-encryption.md`.
