# Wi-Fi Aware plane — which decision governs which symbol

The symbol → ADR routing for Knit's Wi-Fi Aware (NAN) mesh transport: `mesh/wifiaware/` (`WifiAwareTransport` and
its pure policies), with the two journals it keeps in `data/settings/` (`NanAttachJournal`, `NanInitiatorJournal`).
The `wifi-aware-owner` reads it before it writes and the `wifi-aware-reviewer` before it judges (both in
`.agents/personas/`); `AGENTS.md` points here instead of carrying these lines. Each entry names the symbols that
trigger it, the ADRs to read (`.agents/memory/decisions.md` maps an id to its file, amendments included) and, where
there is one, the section of `.agents/context/mesh-transport.md` that explains the mechanism. An entry is an index
into its ADRs, not a substitute: where they disagree, the ADR wins and the entry is fixed. Never toggle Wi-Fi on a lab
phone to test the plane.

Wi-Fi Aware-adjacent routing that lives in another subsystem's file under `.agents/context/` (mostly `service.md`),
because that subsystem shares it: the lonely cadence
(`PowerPolicy`, `NanLonelyPolicy`, ADR 2026-09.kb68 / 2026-09.w3xk, shared with the BLE scan), the foreground type and
`TransportHealth.ForegroundOnly` / `NanSessionFault` (`.agents/context/service.md`'s ADR 2026-09.535d entry), the heal
basket that calls `transport.heal()` (`MeshManager.heal`, ADR 2026-09.6st4), the Wi-Fi Direct hand-over that calls
`MeshTransport.pause`/`resume` (`transfer/`, `.agents/context/direct-transfer.md`), the blob exchange's reads of the
link (`BlobExchange`, `fileInFlightTo`, 4tx5 and on) and the field log's `field.record(…)` calls (ADR 2026-10.a239).
The framework-internal evidence behind most of this file — the request cache, the 0-NDP ghost, the per-role NDI —
is in `docs/NAN_CONCURRENCY_REAUDIT.md` and `docs/DIGEST_PULL_REATTACH.md`.

## Entries

- **When touching `startResponder` / `stopResponder` / `recycleResponder`, `NanServePolicy`, `beginConnect` /
  `beginAccept` / `anyLinkActivity`, `responderPinsNdi`, `initiateTo`, `driveSync`, `SETTLE_MS`, the quiescence
  constants (`QUIESCENCE_MS`, `RESPONDER_QUIESCENCE_MS`, `RESPONDER_MAX_HOLD_MS`), `INITIATOR_RELEASE_GRACE_MS`, or
  `sessionCycleWithSettle` / `SESSION_CYCLE_SETTLE_MS`:** READ ADR 004 and the "Per-peer responders" and "One NAN data
  interface" sections of `.agents/context/mesh-transport.md`. One accept-any responder, built from the publish
  session with no peer handle, multiplexes inbound NDPs on the one NDI (capped by `NanServePolicy`, one data path
  reserved for our own outbound); each initiate is its own network and needs its own NDI, so outbound stays single
  and the larger id initiates. The responder request is unregistered **only while an NDP it serves is alive** (an
  EOF-driven end proves it; the framework then tears down cleanly) — unregistered at zero NDPs it becomes the
  `role=1 state=104` ghost that pins the NDI until NAN goes down. A pin the recycle missed is cleared by a session
  cycle (the last client's close is NAN-down, which wipes the request cache) after a fixed 2 s settle, never by
  waiting on the availability broadcast, which lags seconds on a dark screen. Only subscribe is ever re-armed; every
  `requestNetwork` but the responder's takes the timeout overload. The whole lifecycle runs on the `handler` thread,
  each attach stamped by `attachGen` so a stale callback closes what it was about to create.
- **When touching `NanConnectPolicy` (`dropHandleOnFastFail`, the fail streak and its backoff), `FAST_FAIL_MS`,
  `HANDSHAKE_TIMEOUT_MS`, `failConnect`, or the `discovered` map:** READ ADR 2026-09.9dnk (its handle half). A first
  fast `onUnavailable` is a stale handle (drop it, re-arm); a second in a row keeps the handle and backs off 2 → 60 s,
  because the fresh handle failing too means the responder, not the handle — dropping it drives the
  discover → initiate → fail livelock. A `PeerHandle` is valid only on the session it was learned on: **any path that
  closes `subscribeSession` clears `discovered` with it** (`rearmSubscribe`, `sessionCycleWithSettle`, the NAN-down
  branch, `stop`), or `initiateTo` pairs a fresh session with a dead handle and `needsRediscovery` reads the stale
  entry as "held" and suppresses its own repair. As of 2026-10-09 `reattach`, `onSessionDead`,
  `onAwareSessionTerminated`, `pause` and `onSessionConfigFailed` drop it without clearing the map: an open gap
  against the ADR (#144), not a precedent.
- **When touching `checkWedge`, `NanWatchdogPolicy`, `RESPONDER_REFRESH_MS` / `WEDGE_RESTART_MS` /
  `MAX_RESPONDER_REFRESHES` / `WEDGE_CHECK_MS` / `REATTACH_COOLDOWN_MS`, `lastReattachAt`, `syncOwedSince`,
  `anySyncOwed` / `anyReachableSyncOwed` / `corroboratedPresent`, `onForeignReachable` / `onForeignNear` /
  `foreignNear`, `NanSyncPolicy.corroborated` / `evidence`, `MeshTransport.near`, `Action.DeferRestart` (`decide`'s
  `visible` / `callLive`), `NanWatchdogPolicy.Tier2Notes`, or the Tier-2 kill's
  `canReclaimForegroundService` gate:** READ ADR 2026-09.9dnk (its 2026-10-20 and 2026-11-03 amendments) and ADR 043.
  While peers blind their Bluetooth adverts (ADR 2026-11.xp6d), `near` holds no unresolved strangers. The watchdog's
  clock is an **owed episode** (a sync owed to a reachable peer with no link forming), never time since the last
  link. Tier 1 (45 s) is a session cycle, uncorroborated so the smallest id — everyone's pure responder — heals itself
  with Bluetooth dark, capped at three per episode so Tier 2 stays reachable; Tier 2 (180 s) is a process kill, only
  for a peer linked here or that another short-range plane hears **near** (`near`, never `reachable`: a Coded advert
  at −101 dBm reaches far past an NDP), never while Knit is in use (UI on screen or a call running: `DeferRestart`,
  clock and count kept), and only when the service can come back (043) — so never on a non-exempt API 31+ phone, by
  design. Neither deferral line may say `NAN data plane wedged` (the soak poller counts it as a kill); each logs once
  per episode through `Tier2Notes`. The cap is right
  only while it is spent before `WEDGE_RESTART_MS`: `NanWatchdogPolicyTest.tier1CannotCycleForeverAndTier2IsReached`
  walks the real cadence.
- **When touching `NanSyncPolicy` / `PeerFacts`, `syncWanted` / `digestSyncWanted` / `bulkSyncWanted`,
  `BulkWantTracker`, `expectBulkTransfer`, `BULK_FRESH_MS`, `suppressDataPath`, `initiateOwed` /
  `initiateOwedToReachable`, `needsRediscovery`, `needsIcmRelight` or `rediscoverDelayMs`:** READ the "Steady-state
  digest parity + BLE suppression" section of `.agents/context/mesh-transport.md` (and ADR 2026-09.m8kc for the
  initiator hold that lives in the same two gates). The bulk term reaches **only** the admission sites (`driveSync`,
  `initiateOwed*`); the watchdog's owed clock, the subscribe re-arm and the ICM relight read the digest-pure gate,
  because a pending image always has Bluetooth carrying it and is never an outage to heal (one bounded exception: the
  held re-arm, next entry). A BLE-linked peer is
  suppressed from every NDP decision. Marks need a fresh sighting (45 s), never the 150 s linger.
- **When touching `holdLink`, `NanLinkHolds` (`mayRearm` / `noteRearm` / `noteLinked` / `exemptsCooldown` / `noteSlowFail`, `DEFAULT_MAX_REARMS`,
  `DEFAULT_MAX_SLOW_FAILS`),
  `NanSyncPolicy.rediscovery` / `heldRediscovery` / `Rediscover`, `PeerFacts.held` / `fresh`, `rearmForDiscovery`,
  `onServiceLost`, `linkEndedAt`, or `ConnCallbacks.noteRead`:** READ ADR 2026-10.79yb (its 2026-10-09 (3) amendment,
  `docs/VOICE_CALLS.md` C-3.11-8) and ADR 2026-09.9dnk (its handle half), then the entry above. A walkie call holds its
  Aware link, and the link's window still closes it every 30 s; the larger id must dial it again. On API 33+ the
  firmware expires a match (`onServiceLost`, logged `service lost:`), and subscribe re-fires `onServiceDiscovered` only
  when the peer's SSI digest moves, so with digests converged the held peer has no handle and nothing digest-pure
  re-arms (#362, trial 2026-11-25: 100–180 s gaps). The held re-arm is the one bounded exception to the digest-pure
  re-arm: a held peer we initiate to, unlinked, undiscovered, heard (`lastSeenAt`) or linked within `BULK_FRESH_MS`,
  and wanted at admission (so a dial follows: never under the initiator hold or a refused claim). A held peer gets no
  bulk fail-cooldown (`BulkWantTracker.note` / `noteFailed`'s `held`, logged `bulk fail-cooldown skipped`): a dial right
  after a window close can fast-fail, and the connect backoff (`NanConnectPolicy`, 2 → 60 s) alone paces it; unheld
  bulk wants keep the 120 s. A slow failure (the handshake timeout: a wedged responder) spends the exemption, two per
  hold episode (`NanLinkHolds.exemptsCooldown` / `noteSlowFail`, logged `bulk fail-cooldown applied … slow fails
  spent`), or the flat 10 s contention backoff would hold the one initiator NDI most of the call. A hold episode's
  budgets live apart from the hold cap's entries, so an eviction never refunds them; only a lapse on the clock or a
  link does. It runs under `REARM_COOLDOWN_MS` and the off-screen latch, logs `why=held`, and spends three re-arms per hold
  episode, refunded only by a link to that peer or a new hold. It stays out of the watchdog's owed clock, the ICM relight
  and the fast tick. A record read off the peer's current proven link stamps `lastSeenAt` (never `lastSightingAt`), so a
  link we just had is a fresh sighting for the next bulk arm. Tests: `NanSyncPolicyTest` (a refusing responder walked
  for a ten-minute call), `NanLinkHoldTest`, `BulkWantTrackerTest`.
- **When touching `NanHopTable`, `emitFastWire`, `dispatchFramed`, `noteReachable`, `pruneAbsentPeers`,
  `REACHABLE_LINGER_MS`, `cueTarget`, `NanCueCodec` (the SSI `|d` digest segment), `icmKeepalive` /
  `ICM_REARM_COOLDOWN_MS`, `sendCoord`'s framing, or `shouldFastSend` on this plane:** READ ADR 061, ADR 030, ADR 060
  and ADR 2026-09.7463, then the coordination-plane bullet of `.agents/context/mesh-transport.md`. A coordination
  frame is a sighting of the **hop** — the (session, `PeerHandle`) it arrived on, named by the last cue there — never
  of `RelayEnvelope.senderId`, its author; an unnamed handle is no sighting. A peer with no link and no sighting for
  150 s is reaped on the heartbeat (a best-effort cue to a gone peer never fails). ICM is kept lit by
  `updatePublish(sameConfig)`, which refreshes the framework's 30 s instant-mode clock without the wedge-prone
  subscribe re-arm, demand-gated so a converged mesh does none. Sealed DM-form chat rides `fastSend`, **targeted**,
  never fanned. Framing is per peer by its advert's capability bits; the legacy `0x01` path stays for older builds.
- **When touching `NanIcmPolicy`, `noteIcmVerdict` / `icmVerdict` / `refreshIcm`, `maybePushIcmBand`, `followAudio`
  (`audioStreaming`), `fiveGhzRules`, the post-cure window (`postCureCycledAt` / `postCureSince`,
  `sessionCycleWithSettle`'s `postCure`, `POST_CURE_ATTACH_WITHIN_MS`), the Wi-Fi watch's frequency map
  (`onCapabilitiesChanged` on `wifiWatch`, `STA_SETTLE_MS`), `FieldEvent.NanIcm` / `NanIcmLit`, or `…debug.NANICM
  --es band`:** READ ADR 2026-10.486r (and kb68's 2026-10-24 amendment). One verdict gives every ICM-enabled config
  its allowed, band and reason, and both builders and every `updatePublish` read it: off while Bluetooth audio streams
  and while lonely (except the 30 s after a demand-driven Tier-1 cure), 2.4 GHz on a STA on 2437, 5 GHz on a STA on
  5745 (or 5220 with 5745 unusable) or with no Wi-Fi network — those two **debug builds only** (`fiveGhzRules`) until
  the cross-band delivery trial passes, since a 5 GHz phone shares only the 2.4 GHz windows with every 2.4 GHz peer —
  else 2.4 GHz. The verdict never decides *when* ICM is lit, except that the relight obeys an off verdict. Off pushes
  nothing; a band change pushes one `updatePublish` per demand-lit window, never under `icmKeepaliveBroken` or a live
  link. The frequency map lives in the callback object's own callbacks, never in `onStaLost` / `onStaAvailable`, and
  an unregistered or unsettled watch is unknown, never "no Wi-Fi". Tests: `NanIcmPolicyTest`.
- **When touching `NanDormancyPolicy`, `dormancyTick` / `goDormant` / `wake` / `startDuty` / `beginDutyWindow` /
  `onCameOnScreen` / `probeActive` / `lastWindowStartedAt` / `PROBE_FLOOR_MS`, `refreshAwareEvidence`,
  `MeshTransport.dormant` / `seesNewcomers` / `awareCandidatesNear` / `awareCandidatesHeard`, `onForeignAwareCandidates`,
  `TransportStatus.dormant`, `AwareSwitch`, `awareSwitchedOff` / `awareWontRun`, `LOW_POWER_OFFERED`, or
  `…debug.NANDORM` / `AWARE`:** READ ADR 2026-10.2t49 (and d44b's 2026-10-24 amendment). A started plane with nothing to
  do and no Aware candidate heard over Bluetooth sleeps after 3 min and wakes on a candidate near, a bulk transfer, a
  blind Bluetooth plane or a duty window that finds someone — never on `heal()`, and never on the app coming on screen,
  which instead runs one probe (`NanDormancyPolicy.probe`, `onCameOnScreen`, the ADR's 2026-10-26 amendment): a duty
  window now, dormant between duties only (a candidate already near wakes `SIGHTING` instead, `nearWhileDormant`), floored `PROBE_FLOOR_MS` (5 min) from the later of `lastWindowStartedAt` and
  `dormantClosedAt`, and dropped (never armed) unless the attach budget allows it now. A probe is a duty window in every
  way and closes `DUTY_EMPTY` (never a close reason of its own: `closeStands` would refuse it); it wakes as `PROBE`,
  logs `aware duty attach: probe …`, and `probeActive` is cleared wherever `dutyActive` is. The dormancy close is its own:
  it refunds nothing of the attach budget (ADR 055), records no `nan_cycle`, and a wake re-attaches only after its
  settle. Dormant reads Healthy unless real evidence (Wi-Fi off, or `isAvailable` false 30 s outside the close's beat)
  says otherwise (`radioOff`); deep idle alone never does, but it sets the advert's "won't run" (`wontRun`: that
  evidence, deep idle or an abandoned attach — "don't count on my Aware right now"), re-read on the idle broadcast
  through a receiver of its own, never `handleAvailabilityChanged` (the ADR's 2026-10-24 amendment). Without a Bluetooth plane that sees newcomers it never sleeps. Tests: `NanDormancyPolicyTest`,
  `CompositeMeshTransportTest`, `AwareSwitchTest`.
- **When touching `attach()`, `NanAttachPolicy`, `NanAttachJournal`, `attachFailStreak` / `attachFailTotal` /
  `attachAbandoned` / `attachStartedAt`, the availability receiver or `handleAvailabilityChanged`, or
  `…debug.NANFAIL` / `NANSTORM`:** READ ADR 052 and ADR 055. Each failed attach strands two binder objects in
  `system_server`, and AMS kills the uid at its watermark with no trace (getknit/Knit#9), so the retry budget is a
  leak budget with three independent bounds: the refundable streak (backoff to 30 min, give-up), a 3 s floor on
  `mgr.attach` that nothing refunds, and a 200-failure lifetime cap refunded only by an attach that succeeds. The
  streak is refunded only by a genuine `false→true` availability edge (a refusing chipset re-broadcasts `true` after
  every refusal), never by `heal()`. Giving up is journaled by build + `Build.FINGERPRINT`.
- **When touching the responder's `onUnavailable`, `refileResponder`, `NanResponderPolicy`, or what refunds
  `responderRefusals` / `responderCycles` in `WifiAwareTransport`:** READ ADR 2026-09.bgk3. A verdict with a
  link, handshake or accept of ours live is the documented knock refusal — re-filed after the floor, never
  counted; a verdict with the interface free is about the request — counted, backed off, and at five in a row
  given up for a session cycle, three per episode, refunded only by the responder's `onAvailable` (never a
  fresh session or the availability edge: the cycle produces both). The tests are in `NanResponderPolicyTest`.
- **When touching `NanInitiatorPolicy`, the `TRANSPORT_WIFI` watch in `WifiAwareTransport` (`onStaLost` /
  `onStaAvailable`), `initiatorHeld` / `releaseInitiatorHold`, `NanInitiatorJournal`, or what `digestSyncWanted`
  / `bulkSyncWanted` gate on:** READ ADR 2026-09.m8kc. A Wi-Fi blip (lost → available in 15 s) within two minutes
  *after* an unlinked initiate of ours is a strike; three hold the initiator role — the responder, discovery,
  cues and the fast plane keep running — refunded only by an initiator link, the user's Try again, or the
  build+ROM stamp, never by `stop`, `heal`, a session cycle or the Aware edge; one probe initiate a day on the
  wall clock. The hold lives in those two gates so the wedge watchdog never counts a held peer as owed (Tier-2 is
  a process kill and the hold is journaled): never read `reconcileWanted` / `bulkWanted.isWanted` around them.
  Not a `NanConnectPolicy` streak. Tests: `NanInitiatorPolicyTest`.
- **When touching `NanMessagePlanePolicy`, `checkMessagePlane`, `sendCoord` / `msgInFlight`, the
  `onMessageSendSucceeded` / `onMessageSendFailed` callbacks, or `…debug.NANMSG`:** READ ADR 2026-09.jjhg. The
  coordination plane (cues + fast path) freezes after a burst while discovery keeps working — a blocked framework
  send queue, or a firmware that fails every follow-up — and the one cure is a NAN restart, which our session
  cycle is because Knit is the sole Aware client. The watchdog reads acks, not health: a send unanswered for a
  watchdog tick with no ack since, or two heartbeats of failures with zero acks *and a fresh sighting*, cycles the
  session under Tier 1's budget (shared `lastReattachAt`, 3 per episode, never with a live link); the episode ends
  only on an ack after it began — never on the cycle or on its own NAN-down beat (that refund is the 9dnk
  livelock). A send on a closed session gets no callback ever, so it is never recorded as in flight. Tests:
  `NanMessagePlanePolicyTest`; on hardware the soak's `nan-outbound-dead` rule.
- **When touching `onSessionDead`, the `runCatching` around `publish` / `subscribe` / `updatePublish`,
  `onAwareSessionTerminated`, `reattach`, or `offScreenBlocked`:** READ ADR 2026-09.535d (the `MeshService` entries in
  `.agents/context/service.md`) and the "API 29–32" section of `.agents/context/mesh-transport.md`. A session call can throw when the
  framework dropped our client without telling us (`invalid uid+clientId mapping`): that is the terminate we missed,
  and `onSessionDead` mirrors `onAwareSessionTerminated`'s cleanup. A location refusal on 29–32 is not a dead session
  (`NanSessionFault.classify`): hold it as `ForegroundOnly`, tear nothing down, retry on `heal()`. `reattach` is
  single-flight and never drops a live sync.
- **When touching `connectAndRegister`, `handleAcceptedSocket` / `admitAndAnswer` / `refuseAccept`, `registerConn`'s
  `proven` / displacement / sealed socket, `NanHandshakePolicy`, `ConnCallbacks`, `teardownPeer`'s `only`,
  `closeUnprovenClaim`, `claimHooks`, or `NanClaimRefusalPolicy` (`claimRefusals`, folded into `digestSyncWanted` /
  `bulkSyncWanted`):** READ ADR 2026-11.264w, ADR 2026-11.8mhs and `mesh/link/LinkClaims`. Both NDP roles run the
  `LinkHandshake` stages under the per-read `soTimeout` until the other side's PROOF is read. The SSI's caps pick the
  **form** and nothing else (`NanHandshakePolicy.opensSealed`: `CAP_LINK_SEAL` there opens with `openSeal`, otherwise
  `dialPlain`); the "both carry the proof bit" decision still reads the reply's caps, never the SSI's. The responder
  tells the forms apart by the first record (`receiveOpening`), writes its `KEY_SHARE` before any admission, and runs
  §7's `refusesPlain` before the malformed check and R1. A sealed outcome registers the `SealedLinkSocket` (never the raw
  socket), armed with `linkSealFailed` at registration and counted `linksSealed`. A seal failure or §7 reply on our
  dial holds the peer on `claimRefusals` (never `LinkClaims`); no key share or no reply stays on the flat retry and is
  never a failed seal. `dialerAlive` is `NanHandshakePolicy.refusal`'s table: alive on bytes the dialer just sent
  (§7, a refused key share, a sealed HELLO refused or broken, a proof that came and failed), not alive on an absence
  (no first record, no sealed HELLO, an unreadable PROOF). R1 runs before the tie-break and the held-link refusal; a held unproven link no longer refuses a dialer offering a proof (R3), a proven
  one still does (R2, NAN's never-replace). Links have identity: a displaced link's late `onLinkDown` must never tear
  down the newcomer, so every teardown that names a link goes through `teardownPeer(…, only = conn)`, and an unproven
  link re-checks `isProofCapable` once it is in `peers` (a capable notice is told once). Every refused accept sets
  `responderPinsNdi` (an NDP landed on the request); only when the dialer is known alive (refused on its HELLO, our
  reply unwritable, a proof failure other than `WHY_UNREADABLE`) and it was the last inbound with an initiate owed is
  the request recycled before the close. No HELLO within the soTimeout or an unreadable PROOF may mean the NDP is gone,
  and an unregister there is the `state=104` ghost: the pin is left to the discovery loop's session cycle. A dial that
  fails after its socket is up closes it and unregisters after `INITIATOR_RELEASE_GRACE_MS`, so the responder sees the
  FIN. A dial of ours refused by an unproven reply or a non-transient failed proof (not `LinkHandshake.isTransient`) is
  held out of the sync gates on a growing wait (2 → 30 min), lifted by a fresh discovery handle (strikes kept) and
  forgotten on `LinkClaims`' capable/released edges — never the flat 10 s contention backoff, which drove the watchdog's
  tiers; a transient proof failure, and a responder refusing us (read as `NoReply`), stay on that flat backoff. Tests:
  `NanClaimRefusalPolicyTest`, `NanHandshakePolicyTest`.
- **When touching `refreshNeighbors`, `recomputeReachable` / `publishReachable`, `linkSecurity`, `linkViewLock` or
  `NanLinkView`:** READ ADR 2026-11.8mhs. `neighbors`, `linkSecurity` (the Diagnostics chip, presentation only) and
  the reachable set's live half are built from ONE read of `peers` under `linkViewLock` (never `lock`), so a racing
  caller's older snapshot can't land last; nothing calls out under it. `linkSecurity` is read off each link's
  `FramedLink.security`, never stored beside it: a node with no live link has no entry. Every change to `peers` (the
  `registerConn` put, the `teardownPeer` remove) ends in `refreshNeighbors`; stop and NAN-down clear both flows.
  Tests: `NanLinkViewTest`.
- **When touching `DigestTracker`'s hold-off (`open` / `onReconciled` / `Exchange` / `Verdict`, `reconcileWanted`'s
  `initiator`), `judgeExchange`, `NanLink.exchange`, `NanLinkLife.answerHeld`, `NanLinkStamp`, `linkToken`, the
  `ConnCallbacks` stamps, or the `custody` reads in `superviseLink` / `teardownPeer`:** READ ADR 2026-11.bmks. Full stores
  never show equal digests again, so the no-progress throttle is judged on custody's progress (`CustodyProgress`), per
  exchange, against that link's own marks (`Exchange`, read at `registerConn`, so a displaced link never judges the
  newcomer). Equal digests: `CONVERGED`, cleared. No digest seen or no exchange: `NO_WORD`, counted as before (so
  `CustodyProgress.NONE` and unproven peers behave as before). Bulk-only, or the digest mark didn't move: `UNJUDGED`. The
  progress mark moved (frames kept from the peer, or releases a later digest judged kept): `MOVED`, cleared. Otherwise
  `STILL`, counted, and `watchFresh`; the three-in-a-minute tally before it engages is kept, because the path after a
  one-way catch-up is the one that proves progress (initiator only). The initiator alone keeps a hold-off; only it
  lifts one on `fresh`, and an unjudged path a fresh lift opened spends the lift. The responder (smaller id) keeps none:
  for a larger peer its digest-pure want (the watchdog's owed episodes and the ICM relight) is false on digest
  divergence alone while it trusts the link, within `RESPONDER_TRUST_MS` (2 × `COOLDOWN_MAX_MS`) of the last data path
  with that peer that came up (it served the peer's dial: proof the link is alive) or closed with the digests still
  different, or of the plane's start (a restart grace, so a responder that restarts, a Tier-2 kill included, cannot
  loop). Observed convergence (a converged last exchange, or equal digests read by the gate) ends that peer's trust and
  its restart grace, so a new divergence is owed at once, as before; bulk wants still count; `forget` keeps the trust
  and `clear` drops it. 1,200 s is above the initiator's worst gap between dials while its one NDI is free (600 s
  hold-off, two 240 s idle ticks, the settle and the handshake: 1,096.5 s); a busy NDI can push past it, which the
  renewal at each path that comes up covers, and a gap past the cap reads as owed, the watchdog's to judge. Cost: a
  responder whose initiator truly wedged after a non-convergent exchange, or right after a restart, notices it up to
  20 min later, and meanwhile doesn't relight ICM for that peer.
  A link is held while a custody answer to its peer rides Wi-Fi Aware (`CustodyProgress.answerCarrier`,
  `answerHeld`) and the path drained (`NanLink.lastDrainAt`, from `FramedLink`'s `onDrained` under `DRAIN_LINE_BYTES`,
  the Aware round) within the side's own quiescence (a path not yet drained: while under one quiescence old), at most
  `SYNC_MAX_WINDOW_MS`: rounds are cut as the path drains
  (release on drain), so the hold only spares a draining answer the initiator's contended linger, and a path that stopped
  draining is not held. The same drain emits `outboundDrained`; `carrier`'s `outbound` is the path's
  `FramedLink.queuedBytes`, no rate (`NanLinkStamp.outbound`). A path cut with an answer live calls `answerCut`, outside
  every transport lock. Frames and
  digests are stamped with the link's proof and `FramedLink` (a digest off a path `peers` no longer holds reads
  unproven), and `linkToken` returns that same link, lock-free; hop-less coordination-plane frames stay unstamped.
  Tests: `DigestTrackerTest`, `NanSyncPolicyTest`, `NanLinkHoldTest`, `NanLinkStampTest`.

## Adding an entry

A new decision about this plane gets a bullet here — the symbols that trigger it, the ADR, and the invariant in a
sentence or two — never a bullet in `AGENTS.md`. A symbol listed nowhere is not exempt: `WifiAwareTransport`'s field
comments carry the incident behind most of its state (`attachGen`, `attachFailTotal`, `lastAvailable`,
`responderRefusals`).
