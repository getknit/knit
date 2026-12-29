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
  Such a copy is also kept apart (`waitingOpen`, 512 a scope) and re-pulled at the next connected round once the
  pipeline adopts the init it rides or its floor ends, or at once when its sender's root moved while it was delivered
  (`ScopeSync.repullOpenable`, `rootGeneration`, C-9.6-6, the relay-reroot contract's rule 4), unless it opened since; once
  ever per (scope, blob) (`rePulled`), so a contact whose inits are adopted every minute buys one more pull per copy. C-9.6-5's
  hold-back asks whether the frame was opened here, matched on sender and id (`InboundPipeline.openedHere`: that sender's
  row, or that sender's committed DM step, since a ctl writes no row), never whether a row exists.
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
  / `SendBudget`, `ScopeSync.sig` / `sigScopes` / `handleSig`, `ScopeCrypto.sealSig` / `openSig` / `SIG_SEAL_VERSION`,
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
  Over a relay alone the holder's re-seals of its outage DMs reach the new scope as held re-seals (`ScopeSync.onReseal`,
  the next entry), since custody keeps the first bytes under an id (ADR 2026-10.dmgw). The crypto half is
  `.agents/context/crypto.md`'s `ownPendingResets` entry.
- **When touching how a re-sealed DM rides the spool — `ScopeSync.onReseal` / `takeStartReseals` / `endStartPass` / `resealsFor` /
  `noteListedReseals` / `heldBack` / `holdBack`, `ResealHold`, `ResealBook`, `ResealMarks`, `Resealed`, `Held.accountOnPush`,
  `SealCache`'s key, `settleBridged`, the `ackedAmong` / `existingAmong` / `dmScopeOf` / `hasMessage` / `resealMarks`
  seams, or `MeshManager.reseal` / `resealAndFlood` / `currentDmScopeOf` / `startScopeSync` / `resealMarkedAtStart`:**
  READ ADR 2026-10.dmgw (and its relay-reroot amendment), the relay-reroot contract §3 (revisions 3 to 8) and spec
  C-4.4-19, C-9.6-1, C-9.6-5. Every re-seal (`reseal()`: the race-loss and keep re-seal, a reset's, dmgw's second pass;
  never `flushPendingFor`'s first flight) hands its signed frame to `onReseal` with the DM scope its root derives, read
  from the ratchet right after the seal and never from the table, which may lag the commit that moved the root. Nothing
  is held while no relay is configured (relays off: those ids' marks go; revision 8) or for a null tag; one made while a
  relay is configured but none connected (before the first reconcile, paused, unreachable) is held and pushed later. `ScopeSync` holds the
  newest per (peer, id), never on a worker, so every relay of the placement folds it: only in that scope, once the table
  lists it live (not retiring, pair or commons), until `sentAt + ttlMs`, the root moving on (`dmScopeOf`), or the DM's
  row ticked (`ackedAmong`; a DM's sealed receipt never reaches custody's `onAck`) or deleted (`existingAmong`), each
  read once per held peer per round and matched on sender and recipient, never the id alone; a failed read keeps the entries and folds none of that peer's that round. 400 per
  peer and 1024 / 8 MiB overall, pushed ones evicted first. It folds and pushes as the `pqkeys` wrapper does, and each
  push accounts it; one the spool already lists (another pusher's) counts as taken (`noteListedReseals`). The hold is in
  memory, beside a persisted mark per message id (`SettingsKeys.SPOOL_RESEAL_MARKS`, transient), added with the put
  under one lock, removed once the newest re-seal was taken at every place it is owed at, or the entry left the hold. A
  place is a (relay, scope): at each relay, every live DM scope of the peer the plan admits and that isn't parked
  (subscribed, in flight or rate-held; `Worker.markPlaces`), and a scope whose copy count is spent counts as taken
  (the session-set contract §11, revision 137 item 1; `ResealHold.MarkPlace` / `markPushed` / `resettle`, which each
  round's flush runs so a scope parked or spent since the push completes the mark). Before, one scope per relay
  settled it. The
  first start of a process (`takeStartReseals`: once per process, after the first reconcile, never an id it holds) hands
  `resealMarkedAtStart` each mark no start re-sealed before (`SPOOL_RESEAL_RESTARTED`), which re-seals the rows still
  ours, unacked and inside 48 h through `reseal()`; the record is written by `onReseal` once that re-seal is held, and
  any other re-seal of the id clears it (a later reset is owed its own start re-seal); a mark a start already re-sealed
  is cleared instead. So a mark costs
  at most one start re-seal ever, a pause and resume none. `SealCache` keys by (scope, id, signature), or the re-seal
  takes its original's blob and never leaves; `held()`'s `associate` by blob id folds a re-seal custody also holds once.
  Receive side (`settleBridged`): a copy whose exact bytes and signature custody holds is `rememberCustodied`; a `chat`
  to us the router did not admit, with no message row (custody holding other bytes under the id from the same sender,
  or none) is released and pulled once more past
  `SeenSet.DEFAULT_TTL_MS` and a tick (C-9.6-5, `spoolResealHeldBack`), then accounted in memory if still not admitted;
  the held-back set evicts nothing, so one met while it is full is accounted at once (`spoolHeldBackFull`), and an id the
  listing drops leaves it. Everything else is accounted. An original dropped while the router kept its id marked (a
  settled downgrade refusal, among others) would otherwise strand its re-seal. Regression: `ResealHoldTest`,
  `ScopeSyncTest`'s re-seal cases, `RestoreOverRelayLabTest`'s #325 case, `ResealOverRelayLabTest`.
- **When touching a session-set peer's scopes or the copy count — `ScopeRoots.sessions` / `SetSessionRoot`, `Scope.set` /
  `sessionTag` / `rank`, `RelayRank`, `ThreadActivity` / `MessageDao.threadHeads`, `ScopeFrames.mayRefill`'s set branch,
  `ScopeSync`'s `castScopes` / `sigScopes` / `noteCounts` / `onResealRun` / `onUnitMoved` / `roundDelivered`,
  `ScopeCopyCount`, `RelayRank.liveDmScopes` / `rerank`, `RatchetSessions.unitMoves`,
  `SpoolCopies` / `SpoolCopyLedger` / `RoomSpoolCopyLedger`, the `spool_copies` and `spool_copy_refunds` tables,
  `ResealHold.retainSessions` / `live(set = true)`, or `MeshMetrics.onSpoolCopyCapped`:** READ ADR 2026-12.p57z and the
  session-set contract's §11 (`knit-pair/orders/session-set/contract.md`, revisions 100, 101, 107 to 109 and 112 to 120).
  A set peer exports a scope per held session (only once accepted, revision 113), each live and never retiring; every own
  frame, casts, sigs and held re-seals included, goes into every one of them, and `mayRefill` asks the set branch before
  the reset gate (revision 108). The fan-out is bounded by the copy count, per relay and never by a clock: our frame at most
  4 scopes and 8 pushes per frame id across signatures (per (frame id, scope's peer) for a frame naming no recipient), the
  peer's own frame one copy into its unit anchor, an attachment 4 scopes per (peer, hash). Only an `ok` or a listing spends;
  a re-push of a counted blob is free. A frame a scope can't count is held aside: never folded, pushed or pulled there, and
  accounted if the listing holds it anyway, so the digests still meet; its attachment stays out of that scope too. A §6
  re-seal run that a heard loss or our own confirmed declaration started (revision 127, `ResealRun.refund`, which
  `beginResealRun` takes from the record only when it starts the run) refunds the peer's pushes once per 6 h, only for a peer the table holds a DM scope for; a
  heard loss also owes one place, keyed on its new session's root tag, and so does our own confirmed declaration, keyed on
  the declared session's (revision 163), granted once that session's scope is in the table and persisted beside the floor
  until the floor ends; one floor covers both causes, and the debt lapses once the named session is no longer held. A run
  inside the floor (revisions 196 to 198, 201 and 208, `SpoolCopies.openDebt` from `judgeRun`) refunds nothing but opens a floor
  debt naming its owed session, with no run stamp (a later floored run owing the same session keeps it and its
  records, one owing another session replaces them); while the floor runs, `ScopeSync.onReseal` records every re-seal toward
  the peer sealed under that session, its id and signature (`recordReseals`, at seal time, whatever path sealed it: the
  run, a quota-held or re-stamped batch, a second pass, the start pass after a restart; never a v1 fallback or another
  session's seal; at most `MAX_DEBT_IDS` DMs, each keeping its newest `MAX_DEBT_SIGS` signatures: once 100 are recorded a
  new DM is refused and none is evicted, revision 208, so a DM past the cap doesn't qualify), and `grantOwed` gives only their entries that session's scope as the freed
  place, every other entry keeping revisions 139 and 165; a recorded copy, held or carried by custody (`mayPush`'s
  `sigHex`; never an original), may take one push past `MAX_PUSHES` into it, and the
  push lapses with the floor while the place stays. While the floor runs the granted place is kept for a recorded copy
  (`keptForRecorded`, a floor grant's only): the original, which custody serves into every scope, took it first in `ResealCopyCountLabTest` and
  left the re-seal a counted scope at 8 pushes. The push past the cap keys on the debt's granted scope, whether a granted
  bonus or an ordinary place already counted (revision 203, `pastCapFor`), spends no extra place, and is once per entry
  per owed session (revision 204): an earlier floored run's re-seal spent it in its own session's scope and left the
  newest session's refused at 8. Floored runs grant an entry at most `MAX_FLOOR_GRANTS` (4) times per floor, one grant per
  owed session, each a place and one push past the count (revision 205). Each floored run whose debt names a session counts
  one, whether its scope was new to the entry or already an ordinary place (revision 208, `floorPlaceFor`; the grant names
  the scope as the entry's bonus either way), and `pastCapFor` takes the push only into a scope a grant reached, so past
  the 4 a floored run gets neither a place nor a push. The entry's `floorPlaces` are its grants and `floorPushes` those that
  spent their push (a subset), persisted in its row's taken list marked `fp:` and `fx:`, clamped at 4; within a floor
  `pushes` reads 12 at most, past that the DM waits for the floor's end, and a refund clears them. A push that would count
  past 8 + 4 is refused (a hard bound in `mayPush`, revision 208; a free re-push or an uncounted copy counts nothing, so it
  still goes). Revision 206: a floored
  run that finds an entry's 4 grants taken (`floorCapped`) judges `PENDING`, so its cause is not settled and the floor's
  end refunds it; `grantPlace` leaves alone a bonus a floor grant set, and skips only such an entry (revision 208: a
  recorded entry no floor grant has reached takes the refund's place); and
  `keptForRecorded` holds back only a floor grant's bonus (in `floorPlaces`), never a refund's place, so a profile or
  `pqkeys` entry is never held back. Revision 207: the 60 s pass's `InboundPipeline.armFloorEndRefunds` (at the end of
  `stepSetTimers`) takes a pending cause as a refund itself, with no run and no re-seal, for a peer whose floor has ended,
  gated by `ScopeSync.floorEndRefundDue` (plane started, a relay carried, the table holds the peer,
  `SpoolCopies.refundFloorEnded`): `InboundPipeline.takeRefund`, which a run's judge calls too, holds a per-peer
  claim in memory (`refundClaims`, a `Mutex` per peer kept only while held or awaited; a run waits for it, only the 60 s
  pass skips it when held, since a run that skipped would seal unrecorded inside the floor the holder just stamped), reads the stored cause (`RatchetSessions.pendingRefundOf`;
  a run carries no snapshot of it), judges it (`onResealRun`) and on a final outcome settles it with compare-and-clear
  (`settleResealRefund`), so it is taken once whichever comes first, and a kill before the settle leaves it pending, the
  refund floor making the retaken refund a no-op; a cause past 48 h lapses in the judge, and a record that
  can't be read is left out of `RatchetSessions.pendingRefunds`, never armed; a peer outside the keep set has its cause
  cleared with no refund (as a run's judge settles it), and a blocked peer receives nothing held (`InboundPipelineTest`'s
  floor's-end cases). The debt persists as a `spool_copies` row under
  `RoomSpoolCopyLedger.DEBT_KEY`, no new column
  (`SpoolCopiesTest`'s floor-debt cases, `RoomSpoolCopyLedgerTest`, `ResealCopyCountLabTest`). A count
  ends 48 h after its newest counted copy's start (`ScopeCopyCount.startOf`), and at once when its end lies further ahead of this phone's clock than
  48 h plus `MAX_FUTURE_SKEW_MS` (revision 164, a clock stepped back; `SpoolCopies.ENTRY_LIFE_BOUND_MS`); a copy's life starts
  at its `sentAt` while that lies at most `MAX_FUTURE_SKEW_MS` ahead, and at now past that (`ScopeCopyCount.startOf`), so a
  frame inside the skew stays counted as long as it is pushable, and one sealed before a step back and pushed again after it
  starts one fresh count per step, never one per derivation. A refund's floor ends 6 h after its stamp or once the stamp lies more than
  `MAX_FUTURE_SKEW_MS` ahead (`SpoolCopies.floorEnded`), one test for a new refund and an owed place alike. Two copies spend
  no place, only a push: a declaration into its armed restore anchor (revision 155) and any copy into the pair scope, an
  attachment's too (revision 166, `ScopeCopyCount.pairCopy`): a pair has one pair scope, so churn can't multiply it, and it is
  the one scope a reinstalled peer with no live session reads. The count is bounded per peer (an eighth of the whole, the largest
  bucket evicted first, ADR 2026-10.7mqm's shape), so one contact's flood can't evict another's counts. A frame one scope
  delivered with a final outcome this round is held for the round's later scopes (revision 101). The seal cache keeps blob ids only (revision 109). The unit's
  rank reads `ThreadActivity`: our own newest `sentAt`, or the peer's newest `arrivedAt` in an accepted thread, never a
  peer stamp. A unit move alone (`unitMoves`) re-ranks only a peer already in the table, in place, and never re-derives it;
  the dgj2 anchor watcher filters the same way. Regression: `SpoolCopiesTest`, `ThreadActivityTest`, `ScopeSyncTest`'s session-set cases,
  `ScopeFramesTest.aSetScopeRefillsOurFlaggedInitsAheadOfTheResetGate`, `StrangerBacklogLabTest`'s set-peer case.
- **When touching which scopes a spool is asked to subscribe and how fast — `SubscriptionPlan` / `RosterPeer` /
  `rosterTie`, `SubPacer`, `ScopeSync`'s `subscribe` / `sendSub` / `scheduleSubPass` / `rateHeldUntil` / `park` /
  `survivable` / `standing` seam, `PlanPeers`, `SpoolConnection`'s `onSubRecordRefused`, `RosterKey` / the
  `spool_roster_key` table, or `MeshManager.planPeers`:** READ the session-set contract's §11
  (`knit-pair/orders/session-set/contract.md`, revisions 104, 108, 110, 111, 115, 117, 119, 121, 124, 125, 128 and 132 to
  135) and spec C-9.1-5. A spool keeps no per-connection count of subscriptions: `maxScopes` bounds one `sub` record, so
  the client measures no room. The plan is the ranking: commons; the units tier, every peer accepted, verified or written
  to on its own DM thread (read from the acceptance check itself), unit member by member (all anchors by activity, then
  all second members; a restore's carried anchor leads its peer's unit); groups; the roster tier, peers whose one
  acceptance is an accepted group's roster, ranked by their groups' activity, ties by an HMAC of the node id under a local
  key (a key that can't be read keeps the table as it was), at most 32, room given in rounds (each voucher's share names
  its top untaken peer, the named taken in rank until full); pair scopes; then the rest. A peer that passes neither tier
  has no DM scope in the plan; a pair-only peer keeps its pair scope. Scope id breaks the last ties, and the order stays
  by activity (revision 135). Records go out paced to the reference daemon's bucket (200 tokens at 50/s,
  one per record and one per entry after the first, at most 7 records in 10 s); every `rate` drains the estimate, only a
  whole record refused halves it, and a clean pass doubles it back. A `sub` entry refused `rate` is held for its `retryMs`
  (5–60 s, 5 s when absent) while the scopes ahead of it stand; a `sub` or push refused `quota` or `pow` parks the scope
  (C-9.1-5), its pushes included. A whole record refused (its `q`, or for a `rate` none: the daemon's bucket refuses
  before decoding) un-marks every scope of each unanswered record; a code the client doesn't know parks them at the
  floor. A pending refund lapses, spending nothing, past 48 h, ahead of the clock past the skew, or once its loss's
  session is gone (revision 133, `SpoolCopies.lapsed`). The standing's inputs are `watchContactAcceptance`'s
  (`AcceptanceInputs`: accepted and verified peers, `blocked`, groups not left, their senders, our first write), and each
  move of them wakes the table (`onScopeTableChanged`), not only the 60 s round; so does a DM we write to a peer the
  standing doesn't admit yet and whose DM scope the table holds (`ScopeSync.onDmAuthored`, the authored set being no
  input of the watcher's). A derivation whose admitted scope set gains a member wakes every worker for a `sub` pass even
  with the table unchanged; a reorder alone (a roster peer's group activity) wakes nobody. Regression: `SubscriptionPlanTest`,
  `SubPacerTest`, `ScopeSyncTest`'s pacing, hold and park cases (`FakeSpool.RecordLimits` strikes like knit-spool),
  `RosterTierLabTest` (its converge bounded under the round).
- **When touching `ScopeSync.reconcile`, `Worker.stop`, or the worker coroutine that hands a pull to `deliver`:**
  READ ADR 2026-10.f82h. A reconcile that drops a relay cancels its worker mid-delivery as a matter of course; the
  delivery survives only because `MeshRouter.handleInbound` finishes what it admitted under `NonCancellable`. Don't
  move a delivery off that door, and don't bound it with a timeout that fires before custody, commit and receipt
  (`SpoolWorkerStopLabTest`).
- **When touching how fast pushes go — `PushPacer` / `paced`, `SpoolConnection.push` / `aput`'s pacing, `ScopeSync`'s
  `pushMissing` / `pushOne` / `PushOutcome` / `putOrRetry` / `ChunkPut.RATED`, or `FakeSpool.RecordLimits`' push bucket:**
  READ spec S-6.4-4 and knit-spool's `SpoolServer` push bucket (`SPOOL_RATE_PUSHES`: 10 a second, burst 4×, per
  connection, `push` and `aput` together; a refusal strikes the record window, 8 in 10 s close). Every `push` and
  `aput` on a connection, the round's, the direct pushes and the group leave's, waits on that connection's `PushPacer`
  (full on each connection, refilled on the plane's monotonic `pace`, drained by any `rate`), so a drain no longer
  strikes on every second push past the burst. A `rate` still waits out its hint (`coerceIn(0, MAX_RATE_WAIT_MS)`),
  then retries the refused blob or chunk once; a second `rate` ends the round (or that attachment). The group leave's
  push keeps its bound and stays detached; one a parked scope kept out goes again when the park ends (`pushLeave`, at
  most three tries). Each relay worker also keeps an `UploadMemo`, a `ChunkMemo` and `StampDemands`: an attachment the
  relay drops alone, under its quota, goes again only after its hour, while a whole scope read as shed gets its uploads
  again at once. A blob sent twice inside the hour waits the hour out, whatever the relay asks next; the memo lives in
  memory, so after a shed that happens only when the stamp held is refused because the relay's UTC day rolled, or when
  we never held a stamp for that scope (another member created it); never after a restart. Regression: `PushPacerTest`,
  `UploadMemoTest`, `ChunkMemoTest`, `StampDemandsTest`, `ScopeSyncTest`'s paced 400-frame and cross-scope drains (at
  most one strike, no close).
- **When touching `ScopeSync`'s stamp mining (`stampFor`, `StampMiner`, `mineStamp`):** a search that runs its whole budget
  and finds nothing is remembered per (scope, UTC day) at its bits, in memory and shared by every relay's worker
  (`ExhaustedSearches`): an ask at those bits or more that day doesn't mine; fewer bits does. A search stopped by
  `alive` records nothing. A stamp found is remembered the same way, with the bits its hash actually meets
  (`FoundStamps`): an ask at those bits or fewer that day takes it without mining, so dropping a refused stamp costs no
  search unless the relay raised its bits. Regression: `ExhaustedSearchesTest`, `FoundStampsTest`, `ScopeSyncTest`'s
  search cases.
- **When touching `MeshController.leaveGroup`, `MeshManager.sendGroupLeave`, `ScopeSync.pushGroupLeave` /
  `firstWithin`, `SpoolPow.stamp`'s `alive`, or what leaving a group purges:** a leave purges the group's root
  (`GroupRepository.leave`), so the next derivation drops the only scope our `groupleave` may ride
  (`ScopeFrames.eligibleForGroup`), and an acceptance move re-derives at once. Before the tombstone the leave is pushed
  into the group's scope on every connected spool, each push launched on the plane's own session (off the caller's
  thread, one push's throw ending no other); the caller waits at most `GROUP_LEAVE_PUSH_MS` (5 s) for the first to land
  and never cancels the rest, so a push queued behind a round or mining a stamp lands later (`Worker.leavePush` /
  `LeavePush` pins the scope's subscription, its demanded stamp and the stamp itself until the push's job ends, since a
  derivation forgets a dropped scope's, `forgetScopesNotIn`; a session already cancelled takes no pin). Mining happens there, never on the caller, and stops with its worker or the
  session (`SpoolPow.stamp` asks `alive` every `ALIVE_EVERY` attempts). The custodied copy still goes by radio. A spool not
  connected may never get it from us. `MeshController.leaveGroup` is the one entry point (the group screen, the lab, the
  debug bridge), runs whole under `NonCancellable` on the session's dispatcher; the screen's draft and mute clears share
  its `NonCancellable` section. Regression: `ScopeSyncTest`'s group-leave cases (slow relay, a stamp-demanding relay), `GroupLeaveLabTest`
  (cancelled mid-leave; queued behind a busy round), `LeavePushTest`, `GroupDetailsViewModelTest`, `SpoolPowTest`, and
  `InternetPlaneLabTest.twoIslandsShareAGroupThroughOneRelayAndADepartureRotatesTheScope` under chaos.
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
