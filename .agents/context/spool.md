# Spool / internet-relay plane — which decision governs which symbol

The symbol → ADR routing for the internet-relay (spool) plane: scopes, relays and homes, tickets, uploads, the commons
room, relay invites, and how a Nearby-room ✓✓ gets home over it. The normative spec is `docs/SPOOL_PROTOCOL.md`.

Each entry names the symbols that trigger it and the ADRs to read (`.agents/memory/decisions.md` maps an id to its
file, amendments included). An entry is an index into its ADRs, not a substitute: where they disagree, the ADR wins
and the entry is fixed. `grep` this file for every symbol you touch; `AGENTS.md` routes here instead of carrying these
lines.

## Entries

- **When touching spool presence or what counts as a peer being on a relay**: `ScopeSync.notePeerPresence`,
  `ScopeStatus.peerSeenAt` / `peerLiveAt` / `ownUploads`, `spoolPresentPeers` / `spoolRoutePeers`, `presentPeers`,
  `isPresenceEvidence` / `isRouteEvidence`, `SpoolUploadLedger` / `RoomSpoolUploadLedger`, the `spool_uploads` table,
  `castCovers`. READ ADR 2026-09.2ajk (a scope existing, converged or connected says nothing about its peer: only the
  peer's own recent frame does) and ADR 2026-11.b9q8. A blob this phone uploaded is never the peer's presence, because
  we push the peer's own frames into our pair scope and pull them back after a restart or a sweep. The ledger is
  written before the push. The routes (the LoRa cover, `AckSync`, `ReadSync`) read `peerLiveAt`: a live event new to
  us, or a frame under 15 min old stamped at its `sentAt`. The dot and the UI keep `peerSeenAt`. Presence is never a
  gate. The field case is `RoomTickPlanesLabTest.aContactWhoNeverDialledARelayIsNotCoveredByOurOwnUploadsOfHisFrames`.
- **When touching §9.6's accounted set or what a restart re-pulls**: `ScopeSync`'s `account` / `accountedFor` /
  `pruneAccounted` / `adoptAccounted` / `flushAccounted` / `persistUntil` / `custodied` / `accountAgedOut`,
  `MeshRouter.handleInbound`'s answer, `SpoolAccountedLedger` / `RoomSpoolAccountedLedger`, the `spool_accounted` table,
  `InboundPipeline.mayOpenLater`. READ ADR 062, ADR 2026-11.p76f and ADR 2026-11.jkmw. "Custody holds it" is a live row
  (`ForwardStore.frame`), never `has`, which counts an expired row the sweep has not reclaimed. A blob custody kept at
  delivery is accounted once custody drops it, since `accepted` keeps it from being pulled again. Both ledgers load at the
  top of `reconcile`, under its lock, never beside it: an event's reconcile beat the old load. The set is kept across
  a restart for DM and pair scopes, per (spool, scope), ids only, written after the delivery that made them. A commons
  is never written (a leave deletes the posts, so a kept id would hide them on rejoin), and neither is a frame
  `mayOpenLater` names: in the 24–48 h band the spool holds its only copy and the restart re-pull is its second chance.
  Nor is a copy `MeshRouter.handleInbound` did not admit: a deduped copy cannot vouch for a frame whose id anyone can
  claim, or whose twin is still decrypting. A scope's rows go only when it leaves a table the worker adopted it in,
  never because a table lacks it yet.
- **When touching how a Nearby-room post's ✓✓ gets home** — `AckSync`'s ride hold / `RIDE_HOLD_MS`,
  `MeshTransport.coveredByInternet`, `ScopeSync.pushDirect` / `presentPeers`, `MeshRouter.handOn`, or
  `MeshManager.ownProfile`:
  READ ADR 2026-09.y5f3 (aa27's ride hold now has a 60 s deadline; the tick then goes to a spool the author
  was recently seen on — a signed `relay = false` frame pushed direct and accounted, never custodied on the
  acker — else over a fast plane that reaches the author, read off `shortRangeReachable` since ADR 2026-10.rp3s
  (LoRa's `fastSend` refuses every room tick, so a LoRa-only author's tick stays parked for a link or the spool);
  every DM-form frame to a spool-present peer stays off the board;
  a node's own profile has one set of bytes per publish stamp) and ADR 2026-09.wkbk (`MeshRouter.handOn` —
  a point-to-point frame addressed to a peer we hold a **live link** to takes that one hop, DM-form chat
  only, which is how a far pocket's tick reaches a board-less author behind the gateway; an acker with no
  board and no spool is still stranded). Then `docs/ENCRYPTED_RECEIPTS_REACTIONS.md`
  §5, spec §9.4 C-9.4-3, and `RoomTickPlanesLabTest` in `mesh/lab/` for the end-to-end shape.
- **When touching relay invites — `getknit.app/r` / `knit://r`, `mesh/spool/RelayInvite`,
  `data/relay/RelayInviteApplier`, `ui/relay/RelayInviteSheet` / `RelayInviteInbox`, the relay row's
  Share / Copy, or the Add-contact preview's relay "Add":** READ `docs/RELAY_INVITE.md` (layout, the
  bearer-link trust rules, golden vectors, the daemon contract) and ADR 2026-09.tmbq. One unsigned link
  carries the relay URL *with* its `?k=` token and the commons secret; it is applied only through the
  sheet (host named, cost stated, the master switch's disclosure folded in), by the one applier both doors
  share — `acceptSpoolConsent()` stays the only consent write (ADR 063), a relay is matched by
  `SpoolUrl.redact`, and a different room secret at the same relay joins a second room beside the first,
  never a rotation (spec C-7.4-18): only the spool's HELLO says a room is gone.
  **Before touching how a spool URL is checked or read — `SpoolUrl.isAcceptable` / `isWellFormed`, `SpoolUrl.host` /
  `hostname` / `canonical`, `RelayInvite`'s `BAD_URL`, `ScopeConfigPolicy`'s URL filter, a card hint's row:** READ
  ADR 2026-11.ut8g. One shape rule (a bare `host[:port]`, printable ASCII, no `\` or `#`) sits inside the dialer's
  own rule, so every door and the dialer refuse together, and every reader splits the authority the way OkHttp does
  (`OkHttpSpoolDialerSocketTest` pins the agreement): the sheet's title, a ticket's `aud` and the socket name one host.
- **When touching `data/commons/`, `mesh/spool/Commons*`, `ConversationKind.COMMONS`, `ui/commons/`, or the relay row's
  Join/Leave:** READ ADR 2026-09.wx8e and `docs/SPOOL_PROTOCOL.md` §7.4. The commons is a private relay's
  group chat: members' `profile` frames pin them through the ordinary door and make them accepted contacts,
  posts are a non-custodial `commons` frame that lives on the one spool that runs the room and never touches
  the radios (`ScopeSync`'s second door, `InboundPipeline.deliverCommons`), and a post ahead of its
  author's profile is parked, never quarantined. `Conversations.isPublicRoom` is true for it on purpose.
  **Before touching a commons reaction (`CommonsPost.reaction`, `sendCommonsReaction`, `applyCommonsReaction`,
  `CommonsStore.postReaction`), a commons attachment (`ChatContent.attachmentKey` / `attachmentName`,
  `CommonsStore.attachmentRefs`, `MessageDao.commonsAttachmentsMissing`, the commons arm of
  `ScopeSync.healAttachments`, `RelayFacts.textOnlyRooms`) or the rotated-invite probe (`ScopeSync.markStale`,
  `SpoolStatus.staleCommons`, `RelayFacts.staleRooms`):** READ ADR 2026-10.xhfr. A reaction rides the room and never
  `sendReaction` (its fallback flooded a private room's message in cleartext); an attachment is keyed like a group's,
  pushed only by its author and fetched only through the scope, so no radio path — a want, a tap, a fetch row — may
  treat a `c-` row like a Nearby one; and at a spool that predates `rooms` a commons SUB declares a TTL one
  millisecond short on purpose — once per connection for a room already stale, which takes no post while it stays so.
  **Before touching how a HELLO's rooms are read — `CommonsAdverts`, `SpoolHello.rooms` / `SpoolCommonsRoom`,
  `ScopeCrypto.commonsTag` / `Scope.commonsTag`, `SpoolStatus.adverts` / `rooms`, `RelayInviteApplier.Room.beside` or
  the relay screen's `RelayRoom` rows:** READ ADR 2026-10.wqu2. One spool may run several rooms, each named in its
  HELLO by an 8-byte tag of its scope id; `CommonsAdverts` is the one reader of `rooms` and `commons`, a spool that
  lists its rooms settles a stale room with no SUB, and nothing reads one room's name or `attach` for another's. An
  invite is never a rotation (C-7.4-18): never leave a room because another room's invite arrived at its relay.
  Behind `BuildConfig.COMMONS` (on in every build since 2.11.0, ADR 2026-09.wx8e's 2026-11-08 amendment; off in the
  slim APK, `-Pcommons=` overrides): the one seam is the `CommonsStore` the DI hands `MeshManager`,
  `InternetRelayViewModel` and `CommonsDetailsViewModel`, null while dark — don't add a second gate downstream of it.
- **When touching how a `pqkeys` frame rides the spool — `SpoolPqKeys`, `ScopeSync`'s `ownPqKeys` / `pqCapable` /
  `ownPqKeysFor`, `ScopeFrames.eligibleForDm`'s `pqkeys` arm or `ScopeFrames.open`'s delivery wrapper for one,
  `MeshManager.spoolPqKeys` / `carriesPq`:** READ ADR 2026-11.d97g, the pqxdh contract's §5 and spec §4.4 (C-4.4-15 to
  C-4.4-18), an amendment shared with knit-ios. A DM or pair scope takes a member's `pqkeys` on sender alone, as it takes
  a profile; a group scope and a commons never take one. Our own goes in only as the one wrapper kept in `identity.key`
  (`IdentityKeyStore.pqSpoolWrapper`: the published payload byte for byte under a new id, `sentAt` now and a fresh
  signature, made under `profileLock`), never the published frame, which C-9.2-1 and the tombstones refuse within the
  week. The round re-wraps it before anything pushes once it is half the scope's TTL old (a clock that stepped back
  re-wraps one from the future too), stores it before the push, and sends it only to a live scope whose peer's pinned
  profile carries `CAP_PQ`. It counts as held there, so the digest folds it and the heal loop pushes it whenever a
  listing lacks it, and each push accounts it (§9.6), so a replaced one folds as accounted and is never pulled back. A
  pulled `pqkeys` is delivered `ttl = 0`, `relay = false` and never flooded on the radios. Key answers and the flood
  serve the published frame, never the wrapper. The crypto half is `crypto.md`'s post-quantum entries. Regression:
  `SpoolPqKeysTest`, `ScopeFramesTest`'s `…pqkeys…` cases, `ScopeSyncTest`'s wrapper cases.
- **When touching the signal lane — `SpoolSig` / `SpoolSigInfo`, `SpoolHello.sig`, `SpoolConnection.canSig` / `sigOut`
  / `SendBudget`, `ScopeSync.sig` / `sigScope` / `handleSig`, `ScopeCrypto.sealSig` / `openSig` / `SIG_SEAL_VERSION`,
  `ScopeFrames.sigEligible` / `openSig` — or how a typing cue is sent or shown (`MeshManager.sendTyping`,
  `InboundPipeline.handleTyping`, `SettingsStore.typingIndicatorsEnabled`):** READ ADR 2026-10.97vs and spec §7.8
  (knit-spool ADR 2026-10.2q49 is the spool half). A sig is a cast's lane with no ticket (S-7.8-4), budgets and a
  seal (`0x05`) of its own, and two signal kinds today (C-7.8-13): a `typing` cue on a DM or group scope, and a direct
  link's `link` signal on the DM scope, which goes as a sig alone, never a cast (C-7.8-17, `ScopeSync.canSig`; ADR
  2026-10.a5yj, `.agents/context/direct-links.md`). A new kind
  is a revision of `sigEligible` and C-7.8-13, never a widened cast or a stored frame, and nothing custodial ever
  joins the set. A sig is delivered `ttl = 0` like a cast and is never presence (ADR 2026-10.fw8g). The Typing
  indicators switch stops cues on every plane, and `handleTyping` shows none from a blocked sender or in a message
  request, whatever plane it came over.
- **When touching the cast set or the cast lane — `ScopeFrames.castEligible` / `openCast` / `sealCast`,
  `ScopeSync.cast` / `canCast` / `castGroup` / `canCastGroup` / `handleCast` / `groupTalkWanted`, `SpoolConnection.castOut` /
  `canCast`, `SpoolCast`:** READ spec §7.7 (C-7.7-9 to C-7.7-15), `docs/VOICE_CALLS.md` §2.7 and the ADRs behind each
  form: a 1:1 walkie's `talk` on the pair's DM scope (ADR 2026-10.79yb's amendment (6)), and, where group casts are on,
  a group mesh call's own `gcall` / `gtalk` on the group's current scope (ADR 2026-12.f92p, C-3.15-20; `calls.md`'s
  group casts entry), whose beacons pass a spool's ticket gate without the unlock (C-7.7-9, #380). A cast is never stored, answered, custodied or presence, is delivered `ttl = 0` and relayed
  nowhere, and nothing custodial ever joins the set; a group's `gtalk` the call layer holds no key for is dropped before
  `canCarry`.
- **When touching where a restored phone's DM scopes come from — `ScopeRegistry`'s `restored` seam,
  `RestoredDmRoots`, `DmScopeAnchors`, `dm_scope_anchors`:** READ ADR 2026-11.dgj2 and `docs/SPOOL_PROTOCOL.md` C-3.1-6
  (#324). A restore carries each DM scope's anchor (id and outer seal, never a root) because its resets replace no
  root and C-3.1-4 alone left a relay-only contact unreachable; the anchor is subscribed as a retiring scope that takes
  our pending reset alone, so `ScopeFrames.mayRefill` is unchanged, and it leaves the table when the session confirms
  or the 30-day window ends; the reset is re-sent every 20 h until then (a `RESEND_OWN` marker under the same init).
  `restoredScopes` comes last before `distinctBy`, so an anchor from a file never shadows a scope this phone derives.
  Over a relay alone the holder's re-seals of its outage DMs never reach a scope: custody keeps the first bytes under
  an id and `ScopeSync` pushes from custody (ADR 2026-10.dmgw). The crypto half is `.agents/context/crypto.md`'s
  `ownPendingResets` entry.
- **When touching `ScopeSync.reconcile`, `Worker.stop`, or the worker coroutine that hands a pull to `deliver`:**
  READ ADR 2026-10.f82h. A reconcile that drops a relay cancels its worker mid-delivery as a matter of course; the
  delivery survives only because `MeshRouter.handleInbound` finishes what it admitted under `NonCancellable`. Don't
  move a delivery off that door, and don't bound it with a timeout that fires before custody, commit and receipt
  (`SpoolWorkerStopLabTest`).
- **When touching the heal round's anchor — `ScopeSync.reanchor`, `reconcileListing`, `handleDigest`, `spoolDigests` /
  `spoolCounts`:** READ ADR 2026-09.wa79 and its 2026-11-14 amendment (#322; `SpoolAnchorLabTest`). The pump writes
  the anchor off the `round` mutex, so a round's re-anchor is a compare-and-set against the anchor it listed against:
  a digest that moved mid-round wins, and its own mark brings the next round. Never write the anchor unconditionally
  from a round, and never take the pump's write under `round` (it would hold events and replies behind a whole heal).
  `pushDirect` folds under `round` (ADR 2026-09.y5f3).
- **When touching `mesh/crypto/scope/`, `mesh/spool/`, or the spool/internet-relay plane:** READ
  `docs/SPOOL_PROTOCOL.md` (the normative public spec; its §13 vectors are pinned by
  `ScopeVectorTest`/`SpoolRecordsTest` — change them only together), then the `ScopeSync` invariants in
  `.agents/rules/mesh.md`. The client plane carries DM **and group** scopes, off by default, with the
  relay/spool-list editor shipped (`ui/relay/`); the scope-config ctl is stored per issuer (`ScopeConfigPolicy`,
  `ScopeConfigRepository`; its crypto half is `.agents/context/crypto.md`'s scope-config entry) and issued by
  `ScopeConfigIssuer`. **Before touching `ScopeSpools` / `ScopePlacement`, `Scope.spools` / `belongsAt`, `ScopeConfigIssuer`,
  `HomeStore` / `HomeRefresher`, `PublicSpools`, `ScopeSync`'s `urls` or `onRelaysChanged`, or a card's `sp` order:**
  READ ADR 2026-10.8kfx and spec §5.1 — each phone lives on one home relay, a scope is synced at its own relays by the
  union rule, a config never makes a phone dial a relay of the peer's choosing, and nothing is issued while the home is
  `public-1`;
  and Tor is still deferred — CHECK `.agents/memory/roadmap.md` before building either, and the spec's Appendix A for
  what runs today. The plane also carries **attachments**
  (`mesh/spool/ScopeAttachments`, spec §4.5/§6.5/§7.3/§9.5) as a separate object class kept out of the
  scope digest on purpose. A group scope derives from the shared
  **group root** (`GroupKeyPayload.gr`, `mesh/spool/GroupRootPolicy`): any member may mint it, and its
  mint / gossip / adopt / departure-re-mint rules are spec §3.2 — read that before touching them. The
  reference daemon lives in the separate `knit-spool` repo. Before touching `SpoolStatus.connected`,
  `OkHttpSpoolDialer.failureReason`, the `no_hello` / `unreachable` verdicts, `InternetGate.routeChanges`,
  or the chat placeholder's `attachmentWait` line: READ ADR 2026-09.vej5 — connected is a completed hello,
  a route that swallows the socket is `unreachable`, and the chat names the *connected* relays only.
  Before touching `RECONCILE_INTERVAL_MS`, who calls `ScopeSync.onScopeTableChanged`, `RatchetSessions.rootChanges`
  or `IntroSync.onPairsChanged`: READ ADR 2026-09.dcah — the scope table derives on its inputs' events and the
  60 s poll is only the net under the calendar; a hook that fires on an unchanged input is the old poll back.
  Before touching `SpoolPow`, `ScopeSync`'s `stampFor` / `stampDemanded`, or what a request does on `err pow`: READ
  ADR 2026-10.rn9j — a stamp goes out only after a spool asked for one (C-8-4), its first ask is retried at once
  and never parked, and the miner allocates nothing per hash (`SpoolPowTest` pins it).
  Before touching `SpoolHello.ticketGates` / `entGates`, `SpoolConnection.gates` / `uploads`, `SpoolUploads`,
  `ScopeSync`'s `uploadsOn` / `spentUploads` / `LocalPass.LOCKED`, `HeldTicket.pseudonym`, `AttachmentRelay.Locked` or
  `RelayFacts.uploadRooms`: READ ADR 2026-10.8t2y (knit-spool ADR 2026-10.h6pt) — each gate is its own bit of
  `entGates` (C-7.6-30); an attachment of ours on a connection the files gate locks is settled with no `ahave` and no
  `aput` while fetching is untouched; a `budget` spends the ticket's pseudonym per relay host in memory, never in the
  verdict journal; and the sender's "Not on relays" marker reads `Locked` only when no connected relay takes this phone's
  uploads. The gate reading and the marker ship in every build; getting a ticket and the readouts stay behind
  `ANYWHERE_WIRED` (ADR 2026-10.swvp).
  Before touching a ticket's `am` (`SpoolTicket.am` / `maxChunks`, `SpoolConnection.uploadLimitChunks`,
  `LocalPass.TOO_LARGE`, `ChunkPut`, `RelayFacts.uploadRooms` / `UploadRoom`), free tickets (`mesh/spool/FreeTickets`,
  `TicketRefresher.uploadWanted` / `freeDueAt`, `data/relay/FreeUploads`, `FreeUploadsNotice`, the `spool_free_` keys,
  `free_issuers` / `free_issuer_am`) or `AttachmentStore.fitted`: READ ADR 2026-10.s3ep and `docs/VOICE_CALLS.md` §2.6
  (C-7.6-32 to C-7.6-38) — an attachment over `am` is never `aput` and `size` locks nothing; a free key asks only
  while an upload waits (no 6 h margin, the hour floor kept), only for a relay in use, and never once the person turned
  free tickets off (on by default; the notice informs, s3ep's amendment); it never rides a backup
  or asks for a badge; a photo is fitted at staging, to the hint only with a free key or none.
  Before touching `DeviceProof`, `DeviceKeys` / `DeviceKeyring`, `data/crypto/AndroidDeviceKeystore`,
  `IssuerAnswer.BoundElsewhere`, `TicketRefresher.move`, the `spool_device:` keys or the relay screen's Move it here: READ
  ADR 2026-10.wk3m and `docs/VOICE_CALLS.md` "Device binding" (C-7.6-39 to C-7.6-46) — every customer-key request carries
  a proof signed afresh, a Keystore refusal sends nothing (an unsigned request to a bound account parks it behind the
  issuer's cooldown), no pair is ever made over or deleted on the Keystore's word (the accepted pair, else the oldest,
  signs), and a move is only ever the person's.
