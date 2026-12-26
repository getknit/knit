# Bluetooth plane — which decision governs which symbol

The symbol → ADR routing for Knit's BLE mesh transport: `mesh/bluetooth/` outside `meshtastic/` and `wear/`, with
`mesh/link/FramedLink.kt` and `mesh/power/ElapsedWait.kt`. The `bluetooth-owner` reads it before it writes and the
`bluetooth-reviewer` before it judges (both in `.agents/personas/`); `AGENTS.md` points here instead of carrying these
lines. Each entry names the symbols that trigger it, the ADRs to read (`.agents/memory/decisions.md` maps an id to its
file, amendments included) and, where there is one, the section of `mesh-transport.md` that explains the mechanism.
An entry is an index into its ADRs, not a substitute: where they disagree, the ADR wins and the entry is fixed.

Bluetooth-adjacent routing that lives in another subsystem's file under `.agents/context/`, because that subsystem owns it: the LoRa/Meshtastic bridge
(`mesh/bluetooth/meshtastic/`), the Wear status server (`mesh/bluetooth/wear/`), the lonely cadence shared with NAN
(`PowerPolicy`, kb68/w3xk), and the blob exchange's reads of the link (`BlobExchange`, `fileInFlightTo`, 4tx5 and on).

## Entries

- **When touching `mesh/bluetooth/BleSideChannel`, `SideCarousel`, `SideScanPolicy`, `SideCapableTracker`,
  `BleFastRoutePolicy`, `BleAdvertPayload`'s flags byte, or `BluetoothMeshTransport.fastFanout`/`fastSend`:**
  READ ADR 2026-09.sjaa and the "page carousel" section of `.agents/context/mesh-transport.md`. The BLE side
  channel carries `shouldFastFanout` frames on non-connectable extended-advertising pages — one
  `FastFrameCodec` unit per 236-B page, never a chain, never presence, never a DM-form frame — gated per
  peer on the advert's flags byte and behind `BuildConfig.BLE_SIDE_PLANE`, on in release since 2026-10-08 with
  trials still owed (CHECK `.agents/memory/roadmap.md`). The receive scan is Off for an all-linked clique with nothing
  streaming (ADR 2026-09.u8qj) — the link copy already reaches every linked peer; don't widen that gate. Its slots are
  enabled again on the presence set's re-assert turns (`BleSideChannel.reassert`, ADR 2026-10.9utz's 2026-10-09
  amendment); the channel's lock is taken before a slot's, never inside a slot's callback. `hasFastPlane` is now true for Bluetooth: the link copy the
  composite used to send lives inside the transport's `fastFanout`/`fastSend`; don't add it back upstream.
- **When touching `CodedPhyPolicy`, `PhyStepper`, `BlePhyControl`, `CodedPhyDiag`, `CodedAdvertPace`, `RangeHunt`,
  `ColdSightings`, `CodedPhyPolicy.coldHunt`, `PhyTuning.oneMWeakDbm`, `AppVisibility`,
  `BleAdvertiser.codedParams` / `setInterval`, `BleScanner.phys`, `BlePresenceTracker`'s per-PHY RSSI,
  `BuildConfig.BLE_CODED_PHY` or `…debug.PHY`:** READ ADR
  2026-10.yvn6 and the Coded PHY section of `.agents/context/mesh-transport.md`. On in release since 2026-10-08: a
  second presence set on Coded (the legacy advert stays), an all-PHY scan, a Coded sighting scored on the 1M scale
  (+12 dB) so every −90 floor is untouched, and per-link 1M ↔ Coded S=8 steps driven by the larger id through a GATT
  handle on the link's ACL — down after five smoothed link-RSSI reads at −88 or weaker, or two once past −92
  (`PhyTuning.stepDownFastDbm`), up after 30 s at −78 or 10 s at −62, and a 1M drop counts as at range at −82 (`PhyTuning.rangeDropDbm`, its own line: the 2026-12-26 amendment); a
  link that flaps backs off its step-up, never its step-down (`PhyStepper.stepUpBackoffMs`,
  `PhyTuning.flapWindowMs` / `stepUpBackoffMaxMs`, #169 — the 2026-10-14 amendment: a late step-down at the edge costs
  the link, a late step-up only throughput). Capability is inferred from hearing the Coded advert — no flags-byte bit. A dialer heard on
  Coded alone is admitted as unsighted (shzv's tie-break holds for 1M), and OFF leaves a link on its PHY. A Coded dial
  gets a 25 s watchdog, and a link that drops at range makes the dialed side's Coded advert fast for 3 min, its
  interval moved in place (`CodedAdvertPace`, `BleAdvertiser.setInterval`; the amendment of 2026-10-02), while the
  dialing side hunts it — lonely gap, Coded windows, no settled floor, whatever other links it holds — for those
  3 min, or up to 30 while Knit is open on a lit screen, which hunts on its own too (`RangeHunt`, the 2026-10-04
  amendment). A 1M hit under `PhyTuning.oneMWeakDbm` (−90 smoothed, raw) leaves the Coded-only clock running, and a
  cold far sighting (unlinked, in `ScanPlan.far`, at or above −90 effective) gets the same hunt or fast advert for at
  most 3 min, gated by `CodedPhyPolicy.coldHunt` (promotion room for a hunt, off under low power, d44b) and bounded by
  `ColdSightings` (one per peer per 30 min, one of each at a time, 3 min of each kind per 30 min phone-wide, each its own budget; spent last) —
  the 2026-10-20 amendment, a draft whose walk trial is owed. CHECK
  `.agents/memory/roadmap.md` for the trials it still owes.
- **When touching `LinkFade`, `PhyLinkStatus.fading`, the `PhyTuning` fade fields, `BlePhyControl`'s read accounting,
  or `liveLinkFading` (`BluetoothMeshTransport`, `CompositeMeshTransport`, `MeshTransport`):** READ ADR 2026-10.79yb's
  ninth amendment. A link fades at a smoothed link RSSI of −95 or on three unanswered reads in a row (counted, never
  timed: the read wait stops across a CPU sleep), and recovers only after answered reads hold −90 or better for 10 s. While it fades, a walkie chunk goes through the relay beside its radio copy. The answer
  must stay cheap: it is asked per chunk, twice a second, on the send path. A link with no PHY handle never fades.
- **When touching `CodedPhyPolicy.pace`, `PhyTuning.filePaceBytesPerSec` / `BLE_PACE_BYTES_PER_SEC`, `PaceConfig` /
  `PaceWindow` / `TransferPacePolicy`, `BluetoothMeshTransport.paceFor`, or `FramedLink`'s `pace`:** READ ADR
  2026-10.8jwn. **Before touching `FeedWindow`, `PaceConfig.windowed`, `BluetoothMeshTransport.windowed`,
  `FramedLink.feedChunks` / `awaitReport`, `RxReports`, or `BuildConfig.BLE_FEED_WINDOW`:** READ ADR
  2026-10.5buf — a file to a peer that reports (an iPhone too since its 2026-10-09 amendment, paired with the iOS half) is clocked by those reports on any PHY (written and not yet held kept under
  the measured drain over the round trip plus a quarter second, BBR-style, no split, no earned budget; on Coded in 1 KiB
  chunks, its amendment of 2026-10-08 (2)), the old pace only for a silent receiver or an older build (silent: no report that lands a new whole chunk, its #149 amendment of 2026-10-27); on in release since 2026-10-08 (its A/B still owed), switched on a debug build by `…debug.LINKTUNE --es feed window|pace`. A Bluetooth file is fed below what the air drains, from one budget split evenly among the 1M/2M links
  feeding a file at once (`txInProgress`), in chunks of two seconds of the share; a paced Coded link keeps its own pace outside the
  split (yvn6's #114 amendment). The stack's queue hides the drain from the sender, so tune against the receiver's
  `rx … in <ms>ms` line — never the sender's `file … in`, which reads size ÷ pace. No wire change.
  **Before touching `LinkBoostPolicy`, `BleLinkBoost`, `BleLinkTuner`, `LinkParamsCallback`, `FramedLink`'s `onBusy` /
  `feeding` / `busy`, `PhyTuning.boostPaceBytesPerSec`, `BuildConfig.BLE_LINK_BOOST`, `LinkTuneDiag` or
  `…debug.LINKTUNE`, or measuring a drain:** READ ADR 2026-10.2da4 (and work item #120). A link's drain is the host's
  buffer share times the interval, so while a file moves either way, a side whose screen is on asks for
  `CONNECTION_PRIORITY_HIGH` (and the MTU once) through one GATT client per link, and lets go 15 s after neither
  direction streams, or at once on screen-off; a dark side only listens. A link's budget rises to 18 KiB/s (12 past four
  LE connections) only while that link *reported* ≤ 15 ms (`earned`; per link since ADR 2026-10.g24x), else 8jwn's
  4 KiB/s. On in release since 2026-10-08, its trial still owed. The trial is `scripts/ble-drain-trial.py --boost on|off`, and the oracle is both phones' HCI snoops read
  by `scripts/btsnoop-drain.py` — the sender's, since only it shows the queue.
- **When touching `FramedLink.queuedBytes` / `handedDownBytes` / `drainLine` / `onDrained` / `fileMoving` /
  `feedReadings`, `FeedMeter.stalled`, `StackEstimate`, `StackDrainPolicy`, `BluetoothMeshTransport.outboundOf` /
  `custodyDrainRate` / `stackEstimates`, or `LinkStamp.carrier`'s `outbound`:** READ ADR 2026-11.bmks (release on drain)
  and ADR 2026-09.tjfb. Custody cuts its next round when the link holds less than one round for the peer, and on
  Bluetooth that count must include what the stack below holds (≥ 120 KB, unreadable): what the link handed down, less
  what the link's rate has drained since. The rate is the feed's own (8jwn's pace, 2da4's boost while earned, 5buf's
  measured drain clamped to the paced share whenever the link may have boosted and doesn't hold the boost now; a
  Coded-dialed link with no PHY read prices as Coded; the link's own outgoing file takes its share), never a contract
  constant. `fileMoving` is the blob plane's own 15 s stall rule both ways (`FeedMeter.STALL_MS`, the writer's oversleep
  discounted), not `feed()`'s deadline. Counted only after the flush returned, never a file's bytes, a keepalive or a
  tag; an ended writer reads `NOT_DRAINING`; the signal fires on crossing the line, never from `close()`.
- **When touching `StartFence`, `BluetoothMeshTransport.start` / `raise` / `stop`, the adapter receiver's `STATE_ON`,
  `registerLink`'s `session` / `releaseAfterStop`, or where `initiateTo` / `acceptLoop` take their session:** READ ADR
  2026-09.wz99 (the pause; its "Not covered" is this gap) and #292. A stopped plane stays stopped whatever reaches it after
  `stop()`. `start()` opens a session token synchronously; its body does every suspending read first, then runs
  everything that registers, raises or launches inside one `fence.ifLive(token)` with no suspension in it. `stop()` closes
  the fence as its first statement, so a raise in progress finishes before the teardown reads its job handles (`bt stop
  waited <ms>ms for bring-up` past 1 s) and a later one never runs (`bt start fenced session=<n>`). Since the stop runs off
  the main thread (ADR 2026-11.tmkt), a main-thread callback can land during it: `stop()` stops the scanner right after
  the fence, `onScanResult` drops a result while `StartFence.admits` (a volatile read, false from the first instruction of
  `close()`, never the monitor) says stopped (`bt scan result dropped (stopped)`, once per stop, debug), and a GATT read
  re-reads it after its job is published and before it sights. `STATE_ON` raises
  under the token live when the broadcast is handled (`bt adapter on ignored (stopped)`). A dial takes the token before
  `beginConnect` (none: no dial) and an accept when `accept()` returns. `registerLink` does its `links.put` (with the GATT
  confirm and the link stamp) inside `fence.ifLive(session)`, so a stale link never displaces one the live session holds,
  and a stop that closes after the put waits for it and tears the link down from `links`. A stale link never reaches
  `links`: its own entries go, it closes with no flap and no backoff, only its own booking goes
  (`DialBookings.releaseOwn`, by identity: `InFlight` is a data class, and a newer session's equal record stays), and its ACL gets the stop's arm (`bt link after stop <id>
  (released)`). A link `links` no longer holds after `framed.start()` drops its doorbell and PHY control and is never
  logged up, counted or proven. A dial that fails after its session stopped releases only its own booking, moves no
  streak, counts no seal and forgets no GATT payload (`bt dial after stop <id> failed reason=<r> (released)`). Nobody calls `ifLive` or `close` while holding `lock`, `servers`, the writer's, the side
  channel's or `ScanHold`'s lock, and nothing inside a raise suspends, blocks on the main thread or waits for the worker.
  Tests: `StartFenceTest`, `DialBookingsTest`; the wiring has no JVM rig (device trial owed: the notification Pause on a linked phone).
- **When touching `BluetoothMeshTransport.superviseAccepted`, `BleAdmissionPolicy`, `teardownLink`, `LinkEvents`,
  `neverSighted`, `LonelyDialPolicy` / `noLinkSince`, or what a held link scores for eviction:** READ ADR
  2026-09.shzv and ADR 2026-09.hj4a. A dialer presence holds is judged by the old tie-break, unchanged — the
  Android mesh must not move. Only an unsighted dialer (an iPhone
  advertises no service data, so it is never sighted and never dialed) is admitted whatever the id order, and its
  second link replaces the first only once the held one is 30 s old. A `CAP_DOORBELL` dialer (an iPhone) counts as
  sighted only if heard within 12 s (`DOORBELL_HEARD_MS`, shzv's AND-3 amendment), so a backgrounded iPhone's re-dial
  gets in. A teardown passes the link it means (`only =`) — never re-key it by node id alone — and only a
  never-sighted link or a `CAP_DOORBELL` one scores the −90 floor out of presence; any other gone from presence −127. The one
  exception to "larger dials" is hj4a's lonely dial: after 180 s with **no** link (`noLinkSince`, the clock the
  scan's lonely cadence shares) a node dials the strongest larger id it sights, one at a time, and it rests on the unsighted admit:
  a responder that sighted the newcomer refuses it and dials it itself. Its oracle, `bt lonely dial <id> (…)`, is
  keyed by the iOS interop harness — don't reword it.
- **When touching `BluetoothMeshTransport.initiateTo` / `superviseAccepted`'s handshake, `judge`, `refusesClaim`,
  `closeClaimed` / `closedForClaim`, `cutAfter`, `registerLink`'s `proven` / `dialStartedAt`, `ProvenDialStreak`,
  `FramedLink.onFirstRecord`, `BleAdmissionPolicy.decide`'s `heldProven` / `offersProof` / `proofCapable` rows or
  `BtDownReason.CLAIM`:** READ ADR 2026-11.264w and `mesh/link/LinkClaims`. A plain dial runs `LinkHandshake.dialPlain`
  under one 5 s `elapsedWait` watchdog (reply and PROOF read alike); the accept reads the first record under one and runs
  `LinkHandshake.answerPlain` under a second, and a watchdog and the handshake settle on one compare-and-set, so a socket
  the watchdog closed is never registered. A sealed link adds one stage on each side, under its own watchdog (the next
  entry). R1 (`refusesClaim`, counted by `LinkClaims`) and a bit-carrying HELLO with no
  nonce close with no reply ahead of every admission row; R3 admits a bit-carrying dialer over an unproven held link
  whatever its sighting, age or the tie-break, and the held link closes only at registration; R2 keeps a proven held
  link from any dialer without the bit. After `answer` the verdict is judged again against the link held now (and R1
  again for an unproven one). Every close before registration goes to `armUnlinked` (#142). A dialed proven link
  resets its peer's streak only at the responder's first record (`ProvenDialStreak`, the responder writes nothing
  before it verified our PROOF); an end before one, inside `CONFIRM_BY_AGE_MS`, is `bt connect <id> failed
  reason=HANDSHAKE` on the streak the dial found. The R3/R4 hook (`claims.onCapable`, start to stop) closes the unproven
  link claiming an id through `teardownLink(…, "claim", only = link)`, and that end bumps no streak. Refusals add
  `bt refused client <id> (claim=unproven)` / `(proof=<why>)` and a late re-judge's `… late=true`, beside `LinkClaims`'
  own lines; `bt connect ok` and `bt accepted client` come only after the proof. Tests: `BleAdmissionPolicyTest`,
  `ProvenDialStreakTest`, `FramedLinkTest`.
- **When touching `BleAdvertPayload.FLAG_LINK_SEAL` / `SEALS_LINKS` / `Parsed.linkSeal`, `LinkSealPolicy`,
  `HeardDevice.linkSeal` / `dialHeard`, `GattPayloads.forgetUnsealed`, the sealed stages of `initiateTo` / `handshake` /
  `boundedDial` / `superviseAccepted`, `registerLink`'s `carrier`, `countSeal`, or `FramedLink`'s `sealViolated`:** READ ADR
  2026-11.8mhs (#286) and its contract (`docs/WIRE_COMPAT.md`'s flag and record rows). Bit 4 of the flags byte says the
  build seals; every advert this build writes carries it (presence, Coded, clear and blinded: one writer). A dial opens
  sealed exactly when the advert heard at the address it dials carries it — kept per address on `HeardDevice`, last heard,
  never OR'd across PHYs or read from presence's latest sighting — and its two stages (`openSeal`, then
  `dialSealed` / `dialTagSealed`) each get their own 5 s watchdog; a first stage the watchdog cut ends the attempt. Every
  end short of a link takes the one `HANDSHAKE` refusal branch keyed on the dial key; a failed seal counts
  `linkSealFailed`, a plain reply with the bit (§7) `linkSealRefused` and `bt dial refused <claimed> (seal=plain)`, once,
  never through `claims`. An EOF or a timeout is never a failed seal. The responder reads the first record
  (`receiveOpening`), refuses a plain HELLO carrying the bit before every other row (`bt refused client <id> (seal=plain)`),
  reads a sealed HELLO under a second watchdog and answers under a third; its other rows are unchanged, now after our
  `KEY_SHARE`. A registered sealed link runs FramedLink over the `SealedLinkSocket` (the raw socket's stamps still feed
  `LinkSilence`), counts `linksSealed` beside `linksProven`, and arms the socket's own fault count, the only count on a
  live link; FramedLink calls `sealViolated` for an inner `KEY_SHARE` / `SEALED` and only closes a plain link (direct
  links share it). A plain dial that drew no reply from an unflagged GATT payload, with our HELLO carrying the bit,
  forgets that payload once (`bt gatt forget <addr> (seal)`, the contract's revision 1); a sealed dial's silence forgets
  nothing (revision 2). `bt connect ok` gains `sealed=` after `durMs=`. Tests: `LinkSealPolicyTest`,
  `BleAdvertPayloadTest`, `GattPayloadsTest`, `FramedLinkSealTest`.
- **When touching a TX power in `BleAdvertiser` (`presenceParams` / `sideParams` / `codedParams`), an RSSI threshold
  on an advert reading, `PromotionPolicy.msUntilDue`, `nextConnectWaitMs`, `mesh/power/ElapsedWait`, or any wait in
  `BluetoothMeshTransport`'s scan loop, connect loop or dial/HELLO watchdogs or `BleGattPayloadReader`'s give-up:**
  READ ADR 2026-10.ryak and ADR 2026-10.pj9w, and the "Discovery keeps wall time" section of
  `.agents/context/mesh-transport.md`. The presence
  advert is `TX_POWER_HIGH` and every discovery set goes out at its power (pinned by `BleAdvertiserTest`); every −90
  floor reads it, so a new advert threshold is sized against HIGH. A dial gated on the clock gets a wake when it comes
  due — the next sighting is not one on a screen-off phone. The waits a relink waits on (connect loop, dial/HELLO
  watchdogs, scan window and pause, the hunting gap, the GATT payload read's give-up) go through `elapsedWait`, never
  `delay` / `withTimeoutOrNull`, which stop while the CPU sleeps; the settled, linked and relaxed scan gaps keep
  stretching on purpose (power budgets — moving one is a battery change). Measure with `scripts/ble-link-trial.py`.
- **When touching `ScanPlan.gapAfterWindow` / `Gap` / `Posture`, `ScanHold`, `ScanDiag`, `ScanStatus`, or the transport's
  `scanHeld` / `scanDiag`:** READ ADR 2026-10.pj9w (the gap's clock) and the `…debug.SCAN` bullet in
  `.agents/context/debug-bridge.md` (#285). The gap after a window is decided in `gapAfterWindow` alone: held, hunt,
  floor, then the duty cycle; `posture` and `lonelyRelaxed` (the `bt scan lonely:` edge) come out of the same decision.
  The scan hold is a debug build's trial lever only (bound in `bindDebugDiags`, ended at stop, at most 120 min on the
  elapsed clock): it takes the hunt's gap and wall time and asks no floor, and moves nothing else (window, mode, PHYs,
  dials, `hunting`). Tests: `ScanPlanTest`, `ScanHoldTest`.
- **When touching `ScanPlan.near`, `BlePresenceTracker.Snapshot.oneMFresh` / `codedFresh`, `BluetoothMeshTransport.near`,
  or `MeshTransport.near` / `onForeignNear`:** READ ADR 2026-09.9dnk (its 2026-10-20 amendment) and ADR 2026-10.yvn6.
  `near` is the set that corroborates Wi-Fi Aware's Tier-2 self-kill: link peers on any PHY, plus peers whose strongest
  reading heard in the latest burst, raw on its own PHY (no Coded credit), is ≥ −90 and that are not
  `CodedPhyPolicy.codedOnly`. A stored `rssi1m` outlives 1M going silent, so freshness is the tracker's own
  latest-burst rule, shared with `smoothed()`. It is built from the same `snapshots(now)` call as `reachable` (so
  `near ⊆ reachable`), cleared at stop and adapter off, and logged in `bt state` (`near=[…]`, with the dormancy
  fields after it). Since ADR 2026-10.2t49 it also ages: `publishReachable()` runs at the end of every presence window
  (`endWindow()`), so an expired entry leaves within one gap. There is still no wall-clock timer between windows.
- **When touching `BleAdvertPayload.FLAG_AWARE` / `flags(aware)` / `advert`, `AwareFlag`,
  `AwareCandidateTracker`, `NewcomerWatch`, `BluetoothMeshTransport.awareCandidatesNear` / `awareCandidatesHeard` /
  `seesNewcomers` / `awareWontRun` / `awareAdvertised`, `endWindow()`, `publishLock`, or `BleAdvertiser`'s `dataStale`
  re-push:** READ ADR 2026-10.2t49, its 2026-10-27 amendment above all. The flag says Aware positively (bit 2, set
  while a peer may count on this phone's Aware: it will run it and is not in deep idle — the 2026-10-24 amendment),
  cleared at once and set only after 60 s held "will run", so Doze windows do not wake neighbours. Main builds from
  2026-10-24 to the amendment wrote bit 2 inverted (never shipped): never mix them with this build in a trial. A peer
  is a candidate only on a service-data sighting with bit 2 set, so a released (2.10.0-or-older) peer never is; a GATT
  read forgets it, and a `CAP_DOORBELL` HELLO or a never-sighted link never makes one. A link counts only while its readback says
  1M or 2M; Coded, unknown or no readback count as Coded.
  The heard set lapses only after 90 s and a whole 1M window without the peer, so it outlives one gap whatever the gap;
  near ⊆ heard. `seesNewcomers` falls at once on adapter off, `stop()` and a scan block's edge, and is set at each
  window's end from whether the scan ran its length registered and unblocked (ADR 2026-12.d33r, the `ScanAccess` entry); `NewcomerWatch` owns it (value, flow and log callback under one lock), and a
  window's token taken before an off edge never writes at its end. A refused data write is re-pushed on the next
  reassert, never in a loop. Tests: `AwareCandidateTrackerTest`, `AwareFlagTest`, `NewcomerWatchTest`,
  `BleEndOfWindowTest`, `BleAdvertiserTest`, `BleAdvertPayloadTest`.
- **When touching `BleAdvertiser.reassert` / `onAdvertisingEnabled`, `AdvertReassertPolicy`, or the transport's
  `advertLoop` / ACL edge receiver:** READ ADR 2026-10.9utz. The stack re-enables its advertising sets around every
  connection and the controller can refuse that (0x0d), reporting it only for a connection *to* the set — never for
  one the phone made — and never retrying. So the transport enables the live presence set again itself: 2.5 s after
  each ACL edge, on a doubling wait after a reported refusal, on a 10 s (no link) / 60 s net, and at once on `heal()`.
  A stopped set must stay down (`stop()` clears what `reassert` would restart). The side channel's page slots ride the
  same turns through `BleSideChannel.reassert` (the amendment of 2026-10-09, #143) — only a slot with a page pushed on a
  live channel, never one sitting out a refused start — with per-slot refusal retries, never `advertKeeper`'s. The ACL receiver is
  `RECEIVER_EXPORTED` on purpose: the Bluetooth app (uid 1002), not `system_server`, sends `ACTION_ACL_*`, so a
  non-exported receiver never fires (the ADR's amendment). Tests: `AdvertReassertPolicyTest`, `BleAdvertiserTest`,
  `BleSideChannelReassertTest`.
- **When touching `mesh/bluetooth/BleDoorbell`, `DoorbellPolicy`, `Protocol.CAP_DOORBELL`, or what
  `BluetoothMeshTransport.writeOnce` rings:** READ ADR 2026-09.dqvb (companion change A4 for the iOS port). A link
  rings only when the peer's HELLO carries `CAP_DOORBELL`, which Android never claims, so Android↔Android links never
  ring (their GATT clients are b8yf's link-up arm, 2da4's link boost and yvn6's PHY control, never with discovery). The doorbell UUIDs are cross-platform law, and the schedule is the port's. `typing`, `blobreq`,
  `blobhave`, `blobhas`, `blobprog`, `blobcancel`, `keyreq` and `pqkeys` (ADR 2026-11.d97g) don't ring. The GATT client attaches to the link's own ACL, closes on a 2 s attach timeout, and lives
  and dies with the link. A ring is a write without response, poked at the enqueue, never after the socket write.
  The lookup runs at link-up and each one that finds the doorbell asks for `CONNECTION_PRIORITY_BALANCED`: an
  iPhone central runs the link at a 720 ms supervision timeout, BALANCED carries 5 s (#102, the ADR's amendment).
  The stack's put-back of the central's own timeout can land after that ask, so `DoorbellPolicy.Balanced` asks again,
  on the hidden `onConnectionUpdated` or a 2 s settle check, at most twice a lookup (the put-back amendment).
- **When touching `OrphanAclPolicy`, `BluetoothMeshTransport.armAcl` / `armUnlinked` / `checkOrphans` / `releasable` /
  `disarmAtStop`, the ACL edge receiver's `EXTRA_DEVICE` read, a refusal or failure path in `superviseAccepted` /
  `initiateTo`, `BleLinkTuner`'s `label` / `released` / `closeAgainLater` / `onNeverRegistered`, `BleDoorbell`'s `onAttached`,
  `LinkTuneDiag.aclArm` (`…debug.LINKTUNE --ez arm`), `FieldEvent.BtOrphan`, or `leLinkCount`:** READ ADR 2026-10.b8yf
  (#142). An LE ACL can outlive Knit's CoC: Android 12's ATT channel never idles out unless a local GATT client held it
  and left, and on Android 16/17 the side that dialed never gets the no-app idle timeout (`gatt_set_idle_timeout …
  status=false (not performed)` at connect, 13 of 13 central links; a peripheral's is set and idles out in 4 s). So every
  ACL a channel opened on is
  armed: a `BleLinkTuner` that asks nothing attaches and leaves, `autoConnect = false`, outside `tuners`, never cancelled
  at teardown — at link-up for every link not served by the doorbell (whose lookup's attach is the arm), and 2 s after
  a channel that never became a link (a refusal, a failed HELLO or dial), only while the ACL's edges say it is up and no
  link or dial of ours is on it. A late Android 12 registration is let go by the tuner's `released` guard. The net is the
  ACL broadcasts, never `getConnectedDevices(GATT)` (it lists other connections only while some GATT server is
  registered): an ended channel's address is watched only while its connect edge was seen and no disconnect followed, is
  released on `diagLoop`'s minute at most twice past a 15 s grace (once after an Android 12 accept-list re-dial; a
  disconnect counts only after 15 s down), re-checked for our own dials at the attach, and is recorded once
  (`bt_orphan`); `stop()` arms and records what is still up and unarmed. The arms are bounded (#150, the ADR's
  amendment): one settle per address in `armUnlinked` (keeping the latest node id), and every arm and release is a
  token-named flight holding one of `MAX_ARMS_IN_FLIGHT` (3) slots until it attaches, or `SECOND_CLOSE_MS` past a
  failure, and none once `BleLinkTuner`'s `onNeverRegistered` says it made no client; HELLO-less arms hold at most
  `MAX_UNNAMED_ARMS` (2), and `check()` releases only into a free slot. `OrphanAclPolicy.tryArm` refuses an unlinked
  arm while one is pending or attached on the address, for `ARM_RETRY_MS` after one failed, and while the slots are full; the last two
  are waited out on the elapsed clock (`msUntilOpen`, twice at most), and a HELLO-less channel still refused is watched
  (never over a named entry, at most `MAX_UNNAMED`). A link-up arm is never refused. The address's arm row outlives a
  channel's end, a superseded arm's failure never downgrades it, and an attached row goes with the disconnect edge, a
  connect edge past `EDGE_TRAIL_MS`, `clear()` and `stop()`; an edge after `stop()` is dropped until `start()`, which
  `raise()` calls before registering the edge receiver and which forgets everything as `clear()` does (a stop's own arm
  holds no token, so it is untouched); `skipped=` on `bt state` counts gate refusals (retries
  included), not channels. Tests:
  `OrphanAclPolicyTest`; `BleLinkTunerEndTest` for the tuner's end (one hook, `onNeverRegistered` when no client
  registered, a late registration let go, the second close on the elapsed clock).
- **When touching `LinkSilence`, `SocketStamps`, `BluetoothSocketLink`'s streams, `BluetoothMeshTransport.silenceLoop` /
  `closeSilent` / `closeOffThread` / `onLinkEdge` / `suspectStack`, `BlePhyControl.lostAt` / `onLost`,
  `FramedLink.sendKeepalive` / `onKeepalive`, or what a `LinkFraming.Type.KEEPALIVE` does:** READ ADR 2026-10.697m
  (#203). A link this phone can show is dead goes down through the ordinary teardown, `neighbors` and `reachable` moved
  before its socket closes off-thread: probes toward a peer that announced itself with a `KEEPALIVE` (90 s quiet; the
  first probe rides the next record this side queues anyway, in practice the 60 s re-offer digest, through
  `LinkSilence.carry` in `sendDigest` / `writeOnce` / `sendFile`, else falls back after `CARRIER_WAIT_MS` on the uptime
  clock; the second 30 s after it on the timer; about 210 s); toward a peer that does not answer, its PHY client's loss after 90 s quiet; and on any
  non-doorbell link, one `write()` sitting 120 s. Toward an answering peer a client loss only probes early, as an edge.
  Unanswered link-RSSI reads close nothing: after a process freeze they timed out 27 in a row on healthy links (the
  2026-10-19 trial). A peer that has sent a `KEEPALIVE` answers each one except one meeting an announce or probe of its
  own still unmatched — a cross-platform rule, though iPhone (`CAP_DOORBELL`) links are exempt from all of it. Stamps are
  bytes on the raw socket streams, never `FramedLink.lastActivityAt` (Wi-Fi Aware's), and a keepalive is never data. An
  edge probes, never closes. `bt link silent`, `bt link probe … via=<trigger>`, `bt link answers`, `bt link edge`, `bt link close slow`
  and `bt stack suspect` (after `LOST` closes only, a soft signal) are new lines; `bt link down: <id> (silent)` is the
  harness's `down`. Tests: `LinkSilenceTest`, `SocketStampsTest`, `FramedLinkTest`.
- **When touching `mesh/bluetooth/LinkInbound`, `BleInbound`, `LinkCallbacks.onInbound`, `FramedLink`'s `onReadEnd`, `FramedLink.readLoop` / `handleFrame`,
  `LinkCrossings.firstCrossingIf` / `forget` / `marksInbound`, `BluetoothMeshTransport.LinkEvents.onInbound`, the `crossings.forget` in
  `registerLink`, the side listener's `tryEmit`, or the lab's `LabLimits.inboundSlots`:** READ ADR 2026-11.43f7 (#331)
  and ADR 2026-09.6nmy, then the "A frame crosses a BLE link once" section of `.agents/context/mesh-transport.md`. A
  link's reader waits for room in the links' lane (`BleInbound.links`) instead of dropping, since the far end already counts the frame crossed
  and skips its re-serves for ten minutes (knit-ios ADR 2026-10.f5zs rule 6 is the iPhone's twin). The wait is a
  suspension inside `readerJob` that `close()` cancels — never a blocking wait. A crossing is marked after the
  hand-off and only while `links[nodeId] === link` (`firstCrossingIf` reads it under `forget`'s lock, and
  `registerLink` forgets after `links.put`), and only for a relayed frame (`LinkCrossings.marksInbound`; ADR
  2026-09.6nmy's #356 amendment: a `relay = false` key sent ahead never passed the sender's router). Pages `tryEmit` into a lane of their own (`BleInbound`, merged with the
  links' lane), so a waiting reader never shuts them out; a full page lane counts `BleSideDrop.INBOUND_FULL`. Wi-Fi Aware
  keeps its drop. Android's L2CAP credit pushback while a reader waits is unverified until the device trial.
  `LinkSilence` is the backstop, unchanged. `bt inbound wait <id>` / `bt inbound waited <id> frames=<n> ms=<ms>
  (room|closed|replaced|ended)` are new lines, one `waited` per `wait` (FramedLink's reader-only `onReadEnd` closes a
  spell at the link's end; no harness reads them yet); `bleInboundWaits` / `bleInboundWaitMs`. Tests:
  `LinkInboundTest`, `LinkCrossingsTest`, `InboundBurstLabTest`.
- **When touching `mesh/bluetooth/LinkStamp`, `BluetoothMeshTransport.linkToken` / `linkProven` / `carrier`, or what `LinkEvents.onInbound` /
  `onDigest` hand on:** READ the `CarryLedger` entry in `.agents/context/blobs.md` (the custody-carry-policy contract §3,
  §6; ADR still owed). A frame or digest a link delivers carries `proven = FramedLink.proven` (a sealed link is always
  proven) and `link` = that `FramedLink`; `linkToken` answers `links[nodeId]`, a lock-free map read that never calls into
  custody, and `linkProven` the held link's `proven` (false with none); `carrier` takes both from one read of `links` (null with no
  link), so a replacement between two reads never pairs the old token with the new proof, so a relink (`registerLink`'s `links.put`) is a new token and the old link's stamps stop matching. A
  side-channel page stays unstamped (`proven = false`, `link = null`). A digest off a link `links` no longer holds (a
  reader mid-decode across a #142 replacement or an R3 displacement) is still emitted, but with `proven = false`, so custody
  never reads it as a relink; a frame off one never gets past `LinkInbound`'s `current`. No `FramedLink` edit, no wire change, no new log
  line. Tests: `LinkStampTest`.
- **When touching `mesh/bluetooth/GattPayloads`, `BleGattPayloadReader`, `BleAdvertPayload.FLAG_DIALS_GATT_PEERS`,
  `BuildConfig.BLE_GATT_PEERS`, `BleScanner`'s UUID filter, or `BluetoothMeshTransport.onScanResult` / `sight`:**
  READ ADR 2026-09.kwq2 (companion change A3; knit-ios ADR 2026-09.xzpt) and its section in
  `.agents/context/mesh-transport.md`. A foreground iPhone is found by reading its GATT payload and dialed by the
  unchanged rule (larger id dials); `GattPayloads` is the iOS pacing line for line (one read at a time, 12 s,
  30 s / 10 min waits) plus two Android additions: a 64-address LRU, and a budget across addresses with a yield to a
  ripe dial (the 2026-10-11 amendment, #154: at most 12 charged reads per 10 min; every read that ends is charged,
  a payload read included, because the payload is unauthenticated; only a link's HELLO at the address naming the
  payload's node refunds it, once (`GattPayloads.confirmed` in `registerLink`); a cancel is free and no forget is
  charged; and no new read while the connect loop has a dial it can make, `DialPlan.dialWaiting` over promoted peers
  with an address). A payload lives until one of four rules forgets it: a dial failing before its channel opens
  (never on HANDSHAKE; a tag dial too), a HELLO on a link to the address naming another node (`GattPayloads.helloNamed`),
  60 s of scanning unheard with no link up, and for a blinded payload its slot's edge (`forgetPastEdge`); and, since
  #286, once when a plain dial made from a clear payload without the seal flag drew no reply
  (`GattPayloads.forgetUnsealed`, ADR 2026-11.8mhs; never a blinded one). The flag is set only while the reader runs —
  one build switch gates filter, reader and flag, on in release since 2026-10-08, the trial still owed. A1 (shzv) stays
  whole: it is the fallback that makes a clear flag safe.
- **When touching a blinded GATT payload** (`BleGattPayloadReader`'s blinded branch, `GattPayloads.helloNamed` /
  `forgetPastEdge` / `heard` / `confirmed`'s `Refund.TAG`, `AdvertAliases.announced`, `DoorbellPolicy.characteristicIn` /
  `missing` / `DOORBELL_SETTLE_MS`, `BleDoorbell`'s settle lookup, `BtLines.gattReadBlinded` / `gattBlinded` /
  `gattConfirmedTag`, `BleBlindDrop.GATT_BLINDED`): READ ADR 2026-11.89gg (companion change A11 of knit-ios ADR
  2026-11.prsp, which leads). A blinding iPhone serves two `0xFE30` services (the doorbell's alone, never rotated, and
  the payload's, replaced at each rotation), so every lookup searches every `0xFE30` service. A blinded read is a
  blinded sighting through `blindQueue` / `readBlind`, stamped at the advert that started it, keeping `viaGatt`. Rule 2
  compares a blinded payload with the HELLO's `t` or the node's announced tag, on the worker, never with an id; rule 4
  forgets it 35–65 s past the first slot edge after the read (wall clock, per-read jitter), sparing a linked, dialed or
  read address. A blinded charge is refunded only by a proven link whose `t` or dialed tag is the charged tag. A doorbell
  missing within 10 s of the link's open is retried, never absent; nothing waits on `onServiceChanged`, which never fires
  toward an iPhone (the stack subscribes to Service Changed only after an LE pairing). Who dials is `AdvertOrder.iDial` on
  forms; the one GATT rule beside it is a withheld read's (`GattTargets.withheld`, `GattPayloads.readSlot`,
  `HeardDevice.gattReadSlot`, the transport's `dialAccepted` / `staleGatt`): a target built from a blinded payload gives no
  dial at a held proven link's address (spared by rule 4, so never re-read), nor, read in another slot than now's, while
  its id holds a proven link; read at decide time, the second ending at rule 4's re-read (`StaleGattTargetTest`). Tests: `GattPayloadsTest`, `BleGattPayloadReaderTest`, `DoorbellPolicyTest`,
  `BlindGattReadTest` (the lines and `announced`), `SealedLinkHandshakeTest` (an iPhone's plain HELLO admitted).
- **When touching `AdvertOrder`, `AdvertAliases`, `ExpectedTagTable`, `TagSchedule`, `BlindTag`,
  `BleAdvertPayload.FLAG_BLINDED`, `LinkFraming.Type.TAG_NEXT`, `BleAdmissionPolicy.outOfOrder` / `heldLinkRow` /
  `honours`, `DialPlan.DialKind` / `InFlight`, `DialKeys`, `DialTargets`, `CodedPhyPolicy.dialsBack` /
  `dialsBackAfterDrop`, `FormKeys`, `BlindQueue`, `LinkEventStamps`, `BlindSightings`, `ReplayMarks`, `KeyChurnLimiter`,
  `BtLines`, `ScanPlan.published`, `MeshTransport.onPresenceKeys`, `BleBlindDrop`, `Protocol.CAP_BLIND_ADVERT`, or any
  pre-link `localId > nodeId` in the plane:**
  READ ADR 2026-11.xp6d (Accepted; the pure core, the reader and the writer are built, behind `BLIND_ADVERT`, on in release since its 2026-11-22 amendment). `AdvertOrder.iDial` decides every role
  before a link on advertised forms: a blinding phone dials every clear advert, a clear phone never dials a blinded one,
  two tags go to the larger, and the responder judges a dialer on the form its HELLO `a` names (current or previous
  only). The PHY steps of a live link stay on proven real ids; the dial-back and hunt roles that read
  `CodedPhyPolicy.drives` today move to `iDial`. `AdvertAliases` resolves own tags, then direct contacts' keys (a
  replaced key tried until a tag under its successor is heard, at most a week), then link claims, then responder
  hints (presence only, never suppressing a dial). Contacts resolve by one lookup in `ExpectedTagTable`: every direct
  contact's key listed over `BlindTag.window` of the wall clock (8 hours back, half an hour ahead, every restart),
  moved a slot at a time and rebuilt per contact on a key change, on the confined worker; an unknown tag costs a miss,
  so there is no HMAC budget, deferral or cache. A tag outside the window does not resolve. A tag binds its owner's id
  (the owner-bound amendment), so a key a contact passes on as its own touches nobody else's tags. `TagSchedule` picks the tag to air: never a (slot, restart) at or below the persisted
  per-generation mark, a random unresolvable tag while the clock is behind it or the slot's restarts are spent, a
  `stale` flag (start a new key generation) when the mark is past the window's lead; the announced tag is `reserve`d
  and aired with `take`, and the mark's store throws rather than answers null on error. When to rotate is the
  wiring's, on the confined worker. A claim suppresses a dial
  only while its claimant's own link is held (not a later link from the same id, unless that link's HELLO told the same tag: an
  ended claim then yields its claimant to that hint, ADR 2026-11.89gg's amendment of 2026-11-12, `ClaimYieldTest`), and an unresolved answer never does; the one
  exception is no answer's: a tag and address our own held proven dial reached is not dialed again (`DialKeys.dialHeld`, below). The claim tables are capped (unproven voids and
  ended links' announcements evicted first) and expire off a deadline queue; every claim rule is in `AdvertAliases`'
  KDoc, and its counters never carry a key or a tag. Tests: `AdvertOrderTest`, `AdvertAliasesTest`, `ExpectedTagTableTest`, `TagScheduleTest`.
  The reader (step 5a): every pre-link role reads `AdvertOrder` with my forms as one `AdvertOrder.Mine` snapshot (clear
  in this build), a dial records its kind when it starts, the drop and cold-hunt roles take `dialsBack` on the form the
  link recorded for its peer (presence second, real ids last) while the PHY step stays on the proven ids. The responder
  judges order on forms, `t` and `a` honoured only as `BleAdmissionPolicy.honours` says (a proof offered on the first
  pass, proven on the late one) and `t` only with the tag prefix (#275). The held-link row fires only when `a` names a
  blinded form of mine, never on a quiet or doorbell link, so it is inert while this phone airs its id. A clear dial
  carries `a`, never `t`. A blinded advert is prefix-checked on the scan thread, then hops through `BlindQueue` (latest
  per tag, bounded, stamped at capture and with the radio generation) to one confined worker that runs `AdvertAliases`
  and the key feed alone; a clear advert never waits on it. A resolved sighting lands under the id, an unresolved one
  under its form's `FormKeys` handle (`~zzzz…<n>`: no id can take it, and it shows no tag, so logs and collections are
  redacted by construction; a handle the cap evicts takes its entries with it); `BlindSightings` decides the
  `BlePresenceTracker.Suppressor` (read against the links when the dial is decided: a key's only by a proven link to
  the id, a claim's only by its claimant's own link), the handshake guard (`BlindSightings.current`: an event reaches `AdvertAliases` only while
  its link is the registered one), the history carry (a key's or our own dial's proof carries dwell and addresses; a claim or hint attributes from then on),
  hints' presence-only reach and the replay rule (`ReplayMarks`). A sighting captured before its peer's last link event
  (`LinkEventStamps`) feeds presence and RSSI only. `reachable` and `near` carry resolved and linked peers only; the
  Aware candidate sets also take an unresolved Aware-flagged tag (`ScanPlan.published`). `inFlight` and the backoff are
  booked by `DialKeys.dialKey` (a clear id, or a tag's handle and address), an unresolved form's failed dial also
  advances its address's and its handle's streaks (`DialKeys.addressKey`, `handleKey`), every candidate filter reads backoff through them
  (`DialKeys.backedOff`), and device caches hold the form each address was heard under. A tag dial over 1M that times out forgets the
  address it dialed and the tag's Coded sibling, under the record's key and only while each entry is still that one
  (`DialTargets.forgetDialed`, #309: a toggle moves the peer, and a claim at the old tag would be dialed there until
  presence's linger ends); a clear dial (every release peer) and a Coded dial (range, yvn6) forget nothing. A peer still
  there is re-seen once the scan resumes, and a tag's streaks at any address stay in the book while its handle is present
  (`DialKeys.present`). An ordinary candidate needs a dial target,
  as a lonely one does. A held proven link we dialed at a
  tag holds off that dial key, and only it (`DialKeys.heldDial` / `dialHeld`, `dialedByMe` now maps a link to its key; the
  2026-11-06 amendment: a sighting's answer can outlive the dial that settled it). `DialPlan.InFlight.linkedAtStart` ends
  the zero-wait retry: a dial that began with its peer held backs off, only a real crossing or a record-less end reads
  `DialKeys.linkedNow` as hj4a's carve-out, and such a failure is booked even if its link has gone. A link's end clears
  exactly the keys its refused dials were booked under (`HeldStreaks`, hj4a's 2026-11-06 amendment), only past
  `ProvenDialStreak.CONFIRM_BY_AGE_MS`, so a fork closing inside that age resets nothing (one holding each link that long does
  clear: two refused dials per tag and address in 15 s, within hj4a's limits); never read that back from presence. A dial to a blinded advert (lonely
  only, while this phone airs its id) is `LinkHandshake.dialTagPlain` or `dialTagSealed`, registers under the proven id and feeds `onDialed`; a
  responder feeds a proven dialer's `t` to `onAnswered`, a proven tag-aware link's `TAG_NEXT` to `onTagNext`, every
  link end to `onLinkEnded`, `ACTION_TIME_CHANGED` to `slide`. Keys arrive through `MeshTransport.onPresenceKeys` (fed
  by `MeshManager` from `PresenceKeyRepository.presenceKeysFor` on every change of the keys or the direct contacts),
  every one of a contact's up to three keys listed (a hit under one caps the older ones a generation on, never retires
  them at once), bounded by `KeyChurnLimiter` (one gain per contact per minute, the newest held listing wins, unlisting
  never delayed, a contact that left counted for a day). `CAP_BLIND_ADVERT` is in `LOCAL_CAPABILITIES`; the mesh lab
  withholds it from a node with `LabLimits.blindAdvert` off (`MeshManager.withheldCapabilities`). The `bt …` lines
  that name a dial's peer are built in `BtLines`. Tests: `BlindReaderTest`, `BlindSightingsTest`, `KeyChurnLimiterTest`,
  `DialPlanTest`, `BleAdmissionPolicyTest`, `CodedDialsBackTest`, `ExpectedTagTableTest`.

- **When touching `AdvertWriter`, `TagChoice`, `AdvertRotation`, `StaleLatch`, `PsmRotation`, `BleAdvertiser.retire`,
  `BleSideChannel.rotate`, `SideCarousel.rotate`, `TagSchedule.dropReservations` / `random`, `BleRotation`,
  `BleAdvertWrite`, `RotationTurn`, `SettingsStore.debugBleBlindAdvert`, `BuildConfig.BLIND_ADVERT`, `AdvertDiag`,
  `AdvertStatus`, `AdvertSwitch`, `ForcedRotation`, `AdvertWriter.aired`, `AdvertRotation.View`, the transport's `readvertise`,
  `bringUp`, `rotate`, `rotationLoop`, `acceptLoop`, `advertStatus`, `forceRotate`, `awaitAdvertSwitch` or `dialedByMe`, or
  `MeshTransport.onOwnPresenceKey` / `onOwnPresenceKeySource` on
  the Bluetooth side:** READ ADR 2026-11.xp6d, its "The writer on the air" section (step 5b, Part B1) above all, and its
  "The debug bridge and the harnesses" section (step 6) for the bridge (`…debug.ADVERT` / `ADVERT_ROTATE`: debug replies carry the cause, tag source,
  `resolvable` / `stale` and generations, never a key or a full tag). The writer airs a tag only under `BLIND_ADVERT` (passed
  in, the one seam), the runtime switch (on by default in debug since step 6, `ADVERT --ez blind false` for a harness
  that needs the classic order) and
  extended advertising (null until read, sticky once read true). The bridge's view (`AdvertDiag`, a debug build only) is
  built by `AdvertStatus.of`, which copies no tag out of the forms it reads and takes the reader's tables as counts
  (`AdvertAliases.counters()` and `FormKeys.size`, in the same worker task); `ADVERT_ROTATE` runs through `rotate` with
  `Cause.FORCED` only when `ForcedRotation.refusal` passes (a tag on the air, nothing pending, settling, announced or held,
  no retired server in its 30 s grace, no live link sent a form inside the receiver's two-minute limit). `RotationTurn`'s every pass suspends on the worker, and a rotation that
  does not install looks again only a recheck later (the radio down: not until a wake). Every
  advertiser write goes through `AdvertWriter`'s one snapshot (presence set, Coded set, form, PSM): a push builds from the
  snapshot's form, never the node id while blinded (a payload naming the id is dropped), nothing airs while a rotation's
  tag is pending, no set changes form in place (new form, new instances, the old ones `retire`d and inert), and a bring-up
  is a rotation. `TagChoice` airs a random prefixed tag with no key, when the engine's generation moved past the held one
  (read synchronously, `onOwnPresenceKeySource`) or when the mark store throws, never the id. A change of the own key's
  generation rotates at once and is never held; the session's first key after a random bring-up completes it; reservations
  drop on every key change and at adapter OFF. `AdvertRotation`'s slot turn waits on the wall clock through an
  elapsed-aware wait (a privacy bound: never `delay`, never `// stretches:`), reserves at edge − 3.5 min, rotates at
  max(edge, reserve + 30 s) or at once on a late wake, and holds for a fast Coded window, a hunt, a dial of mine or an ACL
  settle at most `fastHoldMs` from the due time. On Android 11 and later (ADR 2026-12.7fay) each rotation opens a fresh L2CAP server behind 0–15 `SecureRandom`
  throwaways (`PsmRotation`), the old one accepting 30 s more; the side channel's slots get fresh sets and the pages on the
  air at the edge are not re-aired, nor any frame already started. Rotation causes and writer events are counts in STATE only (`bleRotationsByCause`,
  `bleAdvertWritesByEvent`), never logged beside a time, a generation or a slot, never in the field log. `TAG_NEXT` sent,
  the held-row resend and the blinding-only admission row are Part B2's (the next entry). Tests: `AdvertWriterTest`, `AdvertRotationTest`,
  `PsmRotationTest`, `RotationTurnTest`, `TagScheduleTest`, `SideCarouselTest`, `BleAdvertiserTest`, `BleSideChannelReassertTest`,
  `AdvertDiagTest`.

- **When touching `ListenerPolicy`, `ReopenBudget`, `PsmRotation.rotate` / `release` / `onEnded`, `HeldListener`,
  `AcceptLoop`, `ListenerKeeper`, `ListenerHealth`, `AdvertWriter.silence` / `airing`, `TagSchedule.giveBack`, `psmState`, the transport's `listenL2cap`,
  `closeServerSocket`, `onAcceptLoopEnded`, `refuseParked`, `goDark`, `reopenListener` or `upClear`, or anything else that
  opens or closes an L2CAP server:** READ ADR 2026-12.7fay (GitHub #70). Android 10 leaks a stack slot for every closed
  LE listener, shared with every app's RFCOMM, so Android 10 (`LAST_KEEPING_SDK` = 29) keeps ONE: never close a live one there, open no
  throwaway, park it at `stop()`, adapter OFF and `STATE_ON`'s teardown. The accept loop's end is the only evidence that
  it is gone. `parked` is read after `accept()` returns and cleared by `rotate` alone, inside `writer.install`'s prepare
  or the fenced raise; a parked client is closed unread, and its ACL gets a stop's arm, bounded per pause. A death darkens
  the advert and spends a re-open budget (4 per adapter-on, 60 s doubling, one back after a 6 h life). On every API level a plane with no listener is
  retried from `advertLoop` (10 s doubling to 5 min, the elapsed clock), and `_health` is written by `ListenerHealth`
  alone (which also takes Android 10/11's scan block since ADR 2026-12.d33r, the `ScanAccess` entry). `aired` / `form` / `psm` outlive a dark
  advert: ask `airing` for "on the air now". A tag whose open failed goes back unspent. Lock order: the writer's, then
  `servers`; `PsmRotation.listening` is read with no lock, as a rotation holds the monitor through blocking opens.
  Tests: `ListenerPolicyTest`, `KeptListenerTest`, `ListenerWiringTest` (the transport's calls, on its source), `ListenerKeeperTest`,
  `PsmRotationTest`, `AdvertWriterTest`. On the real stack: `scripts/soft-air/good-neighbour.sh --api 29` and `--api 30`
  with the debug APK (no dongle; testing.md, "Good-neighbour check"), which failed 2.14.0 and passes the fix.

- **When touching `TagNextSends`, `LinkFormNotes`, `LinkSilence.onHeldDial`, `AdvertAliases.stillAnnounced`,
  `LinkFormWaits`, `FramedLink.sendTagNext`, `BleAdmissionPolicy.Verdict.RefuseLegacy` / `RefuseHeld`'s
  follow-ups, `LegacyDialerBoost`, `ScanDemandPolicy.endEarly` / `decide`'s `boostUntil`, `KeyChurnLimiter`'s
  relisting, `AdvertRotation.announceDueAt`, the transport's `sendForm` / `announceTag` / `sendCurrentFormOnce` /
  `noteHeldRefusal` / `noteLinkForm` / `noteHandleSighted`, or `MeshTransport.onTagNextRecipients` /
  `onPresenceKeyPassRequester` on the Bluetooth side:** READ ADR 2026-11.xp6d's "announced rotations and the blinding
  rows" amendment (step 5b, Part B2). `TAG_NEXT` is a link record outside `DoorbellPolicy.rings`, sent only to a proven
  `CAP_BLIND_ADVERT` link whose peer the session's predicate hears at the send, and never while the own key is null.
  The lead announcement never moves; a post-rotation send and the held row's resend keep the receiver's two-minute
  per-link limit, never land inside it before a due announcement, and never go while an announcement stands.
  `RefuseHeld` probes the held link's silence (`LinkSilence.onHeldDial`: one probe per answer wait, never a doorbell
  link), never a shorter wait; an excluded peer gets no resend. While blinding, a dialer without `CAP_BLIND_ADVERT` meets
  `RefuseLegacy` first (no reply), and the scan boost it buys is one per five minutes phone-wide and one per half hour
  per claimed id. A handle first sighted after a chase began ends it (expired, kept, not re-armed), once per five
  minutes. A peer's accepted announced tag becomes its link's form at the edge, one note and one wait per link. `Next.resolvable` / `stale` reach the field log as counts only. Tests:
  `TagNextSendsTest`, `LinkSilenceTest`, `BleAdmissionPolicyTest`, `ScanDemandPolicyTest`, `KeyChurnLimiterTest`, `DialPlanTest`,
  `AdvertOrderTest`, `CodedDialsBackTest`, `FramedLinkTest`, `CompositeMeshTransportTest`.

- **When touching `NeighborView`, `AdvertWriter.blindedOnAir`, the transport's `refreshNeighbors` / `neighborsLock`, or
  `MeshTransport.linkSecurity` / `advertBlinded` on the Bluetooth side:** READ ADR 2026-11.8mhs (the seal a link runs on)
  and ADR 2026-11.xp6d (the writer). Both are the Diagnostics screen's and nothing else's: nothing routes, sends or
  custodies on them. `linkSecurity` is each live link's `FramedLink.security` by the id it is registered under,
  published with `neighbors` from one `links` snapshot under `neighborsLock` (no stale snapshot written last; nothing
  else is taken or called under it). `advertBlinded` is what the writer has on the air, set under its lock: false at
  `up` (a pending tag airs nothing yet), the form's `blinded` at `install`, false at `down`; never `AdvertStatus.blinding`
  (what it asks for) nor `form()` alone (`aired` outlives `down`). Tests: `NeighborViewTest`, `AdvertWriterTest`.

- **When touching `mesh/bluetooth/BoardGatt` (`Spec`, `Route`, `Outcomes`, `Link`, `holding`, `hold` / `Hold`, `stackCall`, `mapOk`),
  `BleConnectArbiter`, or `mesh/bluetooth/meshcore/` (`MeshcoreGatt`, `MeshcoreUuids`, `NusInbox`, `NusLinkPolicy`):**
  READ ADR 2026-11.gsqu (its Stage 3c/3d amendment carries the bluetooth design pass's binding rules), ADR 2026-09.hp88
  (the two dial modes), then "The layers" and "The MeshCore client" in `lora-bridge.md`. `BoardGatt` is the one GATT
  client core both board kinds dial through: the four-argument, null-`Handler` `connectGatt` (callbacks inline on a
  binder thread, in order, never the main looper), every notify and read value copied inside the callback, the MTU and
  discovery deferreds `@Volatile`, the deprecated overrides gated below SDK 33, the reported MTU trusted over its status
  (b407293d), every call through `stackCall`. Everything per kind is a parameter, never shared: the numbers and log tag
  (`Spec`; Meshtastic's lines stay under `MeshtasticGatt`, a recipe oracle), the UUID demultiplexing (`Route`), the
  result mapping (`Outcomes`), the arbiter tag and span (`holding`; `lora-dial`, `meshcore-dial`), and the channel's own
  close on every dial that does not open. `BleConnectArbiter` counts holds per tag, so a cancelled dial's `end` never
  clears a newer hold under the same tag. The MeshCore link opens at MTU ≥ 176 (`NusLinkPolicy.MIN_MTU`, the firmware's
  `MAX_FRAME_SIZE`), refuses a write over `mtu − 3` (never a long write), writes `WRITE_TYPE_DEFAULT` only, never dials an
  unbonded board in the background, gives an unbonded TX subscribe the 90-s pairing window with its arbiter hold released
  first (`BoardGatt.hold` / `Hold.release`: no wait on the user pauses the mesh scan), reads a bond refused there as
  terminal (`NusDialResult.BondRefused`), judges a close under an unbonded op on the settled bond (`BondSettle`), and bounds its unlimited notify channel at 1,024 frames or 256 KiB held, past
  which it ends the connection under `NusInbox.STATUS_OVERFLOW` (counted, `MeshcoreGatt.inboxOverflows`), never dropping a
  frame. Tests: `BleConnectArbiterTest`, `NusInboxTest`, `NusLinkPolicyTest`, `BondSettleTest`, and `BoardGattConnectTest` for
  `BoardGatt.connect`'s close discipline (closed on every exit but the one a kind keeps, `Link.close` unregistering
  when the disconnect throws, `Hold.release` once); the GATT behaviour itself is device-verified.
  The core also carries, for every kind: `Route.onRead` (a successful read's value on the binder thread, in order with
  the notifies, before the op completes), `adapterOnEdges` (a count of `STATE_ON` broadcasts, so a fast bounce that
  leaves `adapterOn` true still moves it; shape 3), `remoteLeDevice` (API 33+, the address type named),
  `Link.requestConnectionPriority`, `Link.serviceUuids`, `leScanner` (fetched afresh per call), `Route.onLinkParams` (the
  hidden `onConnectionUpdated` through `LinkParamsCallback`), and a connect reported on a link already closed is let go
  from the callback's own client and logged `<what> late connect on a closed link: let go` (Android 12's late
  registration, b8yf). Arbiter tags: `lora-dial`, `meshcore-dial`,
  `gatt-read`, `ptt-dial`.

- **When touching `mesh/bluetooth/ptt/` (`PttProfiles`, `PttProfile`, `PttPress`, `PttLinkPolicy`, `PttEventOrder`,
  `PttLinkSession`, `PttDialer`, `PttButtonGatt`, `pttButtonLink`, `PttDropRun`, `PttWakeOnce`, `PttChoicePolicy`, `PttCompanionChooser`) or the `ptt/PttButton.kt` seam it implements:** READ
  GitHub #71's plan (the bluetooth and security design passes of 2026-12-13), ADR 2026-09.hp88 (the two dial modes) and
  the `BoardGatt` entry above. A puck sleeps and advertises only after a press: one direct dial of at most 10 s on arm
  and on a sighting (`PttLinkSession.advertising`, or a hit of its own sighting scan, at most one per 30 s), else
  `autoConnect` alone, re-registered every 30 min on the elapsed clock and on every `STATE_ON` edge; no per-drop dial and
  no hourly direct net. A refusal inside 3 s, a connect that never started and a failed setup back off (5 s doubling to
  5 min); only a window that ran out goes straight to a background registration. When the stack can't place the puck (type
  unknown on any API or random before 33 and not bonded, two background refusals at once in a row, an unbonded puck after
  a `STATE_ON`) no client is held: WAITING, and a low-power sighting scan (`PttButtonGatt.sight` on `PttLinkPolicy.sightPlan`, filters
  ORed and every hit's address checked in the callback: the address alone for a public address; the profile's service
  for a random one, since the typed `setDeviceAddress` is not public; both for an unknown type (every chooser result
  below API 35); every family's service for `PttProfiles.AUTO`) in 10-min windows, starts at least 60 s apart against the app's 5-per-30-s budget, as
  the mesh's own scanners pace theirs, held off and stopped while `BleConnectArbiter.busy`, and logging
  `ptt sighting scan start filter=address|service|address+service`; its hit takes `advertising`'s path and the dial is direct. A direct dial a
  sighting earned that runs its window out (or is refused late) counts as a failure: the next sighting dial, and the next
  sighting scan, wait `backoffMs` (5 s doubling to 5 min), reset by a link, so a puck that is seen and never takes a
  connection is not dialled every scan gap for ever (cbbb1e0c's shape). A subscribe that times
  out while the bond reads BONDING lets `ptt-dial` go and waits up to 30 s for the bond with the link kept (closing would
  abort the system's SMP); bonded, it subscribes again. An auth status at the subscribe (5, 15, 137), a bond that did not
  complete there, or a puck armed bonded (read once the adapter is on) that lost its bond is `NEEDS_PAIRING`, terminal, never retried in the background; no known service twice in a row
  is `FAILED`. Before API 33 a random-address puck is dialled only straight after a sighting, never left on the accept
  list; on 33+ it is dialled with its type; a non-static random address is followed only bonded. Decoding is exact-byte per
  family (`PttProfilesTest` pins the BS-PTT's `01 00` / `00 00`): anything unlisted is `Other`, never a press; a family is
  added only from a hardware capture; AINA's config bits are not written. The binder thread only decodes and `trySend`s
  into one unlimited channel per dial (the state read through `Route.onRead`, the disconnect too); `PttEventOrder` holds
  what came before the subscribe until `LinkUp`, and adds a read's `Down` only when nothing said down. No MTU exchange;
  every setup op bounded; `ptt-dial` held for connect and setup only; LOW_POWER asked after setup and again 4 s later.
  The puck's own parameters land about 5–10 s after the link comes up, and last when its request arrives while our timed
  re-ask is in flight (the host applies the last ask), so the settled
  ones (`PttOpenLink.linkParams`, a successful `onConnectionUpdated` only) that give the puck fewer than 4 listens per
  supervision timeout (`PttLinkPolicy.paramsTooSparse`: interval × (latency + 1) against the timeout, never one latency)
  get LOW_POWER asked again once they have stood 8 s on the elapsed clock, at most 3 times a link, refused or silent asks
  included, then `ptt … conn params still sparse after 3 asks: kept` (ADR 2026-12.9f2t, the 2026-12-22 amendment).
  `disarm` closes every client synchronously and drops what an earlier arm queued (generations). An armed puck holds one
  of the host's 8 LE connections while it is linked, beside the mesh's links. Nothing reserves it until the stack drops
  the puck for want of one; the mesh then gives up a link and keeps that slot until the disarm (the next entry). Logcat tag `PttButton`,
  lines start `ptt `, the address cut to its last two octets. Tests: `PttProfilesTest`, `PttLinkPolicyTest`,
  `PttLinkSessionTest`, `BoardGattConnectTest`; the GATT half is device-verified only (P9 + BS-PTT).

- **When touching `ScanAccess`, `ScanAccessPolicy`, `ScanBlock`, `ListenerHealth.scanBlock`, `ScanPlan.BlockedGap` /
  `Posture.BLOCKED`, `BleSideChannel.setScanBlocked` / `SideScanPolicy.restartsDeaf`, `NewcomerWatch.end`'s `why`,
  `location/ScanLocationGate` / `AndroidScanLocationGate`, `FieldEvent.BtScan`'s `blocked`, or the transport's
  `onScanAccessChanged` / `registerScanAccess` / `rereadScanAccess` / `rereadOwed`:** READ ADR 2026-12.d33r (GitHub
  #72; it amends ADR 2026-09.535d and ADR 2026-09.tss4), then this file's 7fay and 2t49 entries. On API 29-30
  `GattService` fixes a scan's location verdict at `startScan` (the Location switch, and the fine-location app-op for the
  uid now) and returns no result and no error for the scan's life; API 31+ never reads it. The scan is still started
  while blocked. The block is read just before each presence window and at its end (the start read blocks the window
  whatever it found; the end read only for `LOCATION_OFF`, since the stack fixes the op at `startScan`, though the end
  read still publishes), at each bring-up before the health goes up, on `LocationManager.MODE_CHANGED_ACTION`
  (`RECEIVER_NOT_EXPORTED`, guarded), on `heal()` and when Knit comes on screen. Those late reads run on the main thread's
  callers, so they never take the start fence's monitor: "stopped" is `StartFence.admits`, and a late read carries the
  `ScanAccess.session()` it was launched in. A2 is `ScanAccess`'s own: a read of an ended session asks nothing, a read
  overtaken by a newer read or an off edge never publishes, no lock is held across the gate's binder calls, and `stop()`
  / adapter off forget the block. The side channel's block state has a lock of its own, never held across a binder call. `ListenerHealth` stays the one writer: radio off, then
  `LocationOff`, then `ForegroundOnly` (`OFF_SCREEN`, from the op's answer, never the API level), then no listener. A
  blocked window is not clean (`seesNewcomers` false, `bt newcomers unwatched (scan blocked …)`), counts no Aware miss and
  no GATT quiet time (rule 4 still runs), hunts nothing, runs no Coded-only window, and its gap is the settled floor
  (stretching; the events that lift a block wake the scan) except one elapsed-clock re-read after a bring-up. A side scan
  running or started while blocked is deaf until restarted; the restart stays owed through the 30 s ration. Lines:
  `bt scan blocked <LOCATION_OFF|OFF_SCREEN> (<why>)`, `bt scan unblocked (<why>)`, `bt location mode ignored (stopped)`,
  `block=` on `bt state`, `ble-side rx → <tier> (unblocked restart)`, `rxDeaf=true` in the side diag. Tests:
  `ScanAccessTest`, `ScanAccessWiringTest`, `BleSideScanBlockTest`, `ScanPlanTest`, `NewcomerWatchTest`,
  `BleEndOfWindowTest`, `FieldEventSchemaTest`. The trial is the API 29 and 30 emulator rig
  (`/media/walter/data/knit-trials/2026-12-23-api30-scan-deaf/`).

- **When touching `AclDropWatch`, `BoardGatt.watchAcl` / `ConnectWait.Dropped` / `Outcomes.droppedByStack`,
  `PttDialEnd.DroppedByStack`, `PttLinkState.NO_SLOT` / `SLOT_FREED`, `PttLinkPolicy.stateFor`, `BleSlotReserve` (`room`,
  `msUntilRoomDue`), `SlotShedPolicy` (`answer`, `choose`), `OrphanAclPolicy.settleMs`, or
  `answerSlotAsk` / `noteOwnEnd` / `shedForSlot` / `effectiveCap` / `slotsFull` / `evict` in `BluetoothMeshTransport`, or
  `pttSlotSpares`:** READ ADR 2026-12.9f2t's second 2026-12-15 amendment and its 2026-12-25 amendment. With the 8-entry GATT table full the stack drops
  the puck with no callback and its background registration is dead. The ACL edges are the only sign and do not pair up, so
  any edge since the dial began with no connect in 2 s is a drop, a 133 waits 1 s for its trailing edge, one disconnect is
  swallowed for 10 s of **awake** time (`OWED_MS`, `uptimeMillis`: a background app's broadcast waits out a suspend; seen
  5.14 s late) after the end of a client that had an ACL (never after one that had none, and not if its own already came), and the adapter going off wins. The watch is
  opt-in and the button's alone; the LoRa boards have the same fault (follow-up). A drop moves no other streak: the
  registration is made again after 1 s doubling to 30 s. **Every drop asks for a slot at once, the first too**: the
  BS-PTT (one button, 2026-12-15) wakes only to a long press and asleep neither advertises nor heeds a short one, so a
  refused one most likely sleeps again and the next drop is the user's next long press. It also hushes new mesh dials and GATT payload reads, for
  30 s and while the ask stands (75 s at most). The answer, in order: a dial or read of ours in flight ends first, and if it
  had connected (`Result.connected`, a dial's failed handshake, or its refused channel with the ACL up; `noteOwnEnd` before it is let go) its ACL going down is the
  slot; then an orphan ACL; then one link, at most one per arming. An awaited ACL still up after 8 s frees nothing and the
  same ask goes on. Never a peer in a call, a walkie session or the button's conversation, a busy link, one under
  20 s or the last one; first a peer another short-range plane of this phone sees (`seenElsewhere`, unfiltered), then the
  weakest, a doorbell link only when no other may go. The cap is captured once, lives in the singleton (a transport
  restart keeps it) and goes on disarm, re-arm and terminal. **`debugCap` is read only through `BleSlotReserve`**, so the
  promotion, the in-flight bound and the admission agree. At the reserved budget nobody is dialed, not even as a swap
  (it would take the button's entry and could evict a spared peer), the scan floors and no payload is read; a link that
  ends reopens its place. `Freed` is the awaited ACL's disconnect, or 8 s for a shed one. **A full table costs two presses**
  with the BS-PTT (2026-12-25): the shed peer dials back and is refused at the budget, and each refused ACL holds the freed
  entry for a while. So at the reserved budget an unlinked channel whose ACL connect edge is already in hand is armed after
  0.3 s (`settleMs`; any other keeps the 2 s), which saves most of the 2.3 s a late arm added to the stack's own 4 s idle timer.
  The button reads NO_SLOT while `room()` is MAKING (an ask stands, or a shed's entry is not free yet: 8 s at most on the
  clock), SLOT_FREED after a freed slot and after any drop once `room()` is KEPT (nothing more will be freed), until a link, the
  adapter off or bouncing, a disarm or a terminal end, and a plain wait once an ask lapsed with nothing freed (a timed
  wake in the registration's wait). Lines: `bt slot …`, and the old `bt evicting …`, byte for byte. Tests: `AclDropWatchTest`, `SlotShedPolicyTest`, `BleSlotReserveTest`,
  `PttLinkSessionTest`, `BoardGattConnectTest`.

- **When touching `BluetoothAudioMonitor`, `BtAudioState` (`of`, `contends`), `BtAudioPolicy`, `OwnDrops`,
  `MeshTransport.radioContended` / `BluetoothMeshTransport.onAudioChange`, or the audio reads of `huntNow` / `floorScan`
  / `earned` / `SideScanPolicy.Inputs.audioContended`:** READ GitLab #362 (the 2026-11-25 group-walkie trial: links
  stalled 5–7 s under HFP SCO while the monitor read A2DP only) and, for the ICM half, ADR 2026-10.486r. The monitor has
  two views. `contended` is A2DP `Streaming` or `Call` (HFP SCO from `BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED` plus
  the HEADSET proxy re-read, or on API 31+ a SCO / LE Audio communication device in a call mode) and drives only this
  plane's own back-offs: the scan floor, the hunt's ban, the link boost's `earned` / `eligible`, `BleFeedPolicy.canEarn`
  and the side scan's LowPower. `streaming` (A2DP alone) is `radioContended`, which ICM and the Diagnostics flag read;
  what ICM does under SCO is the Wi-Fi Aware plane's call. Under `Call` the scan keeps the hunt for a lost peer (a
  `RangeHunt` drop, or an `OwnDrops` one: a link lost on its own at any range on the side that dials back, for
  `fastHoldMs`) and floors only with a link held and nobody lost, since the SCO phone may be its pair's only dialer.
  The A2DP and headset receivers are `RECEIVER_EXPORTED` (sent by the Bluetooth app, uid 1002; shape 7), each in its
  own guard; `recompute` is `@Synchronized` (main thread and the diag loop). The transport follows the state, not `contended`:
  a change that tightens wakes no scan; one that relaxes (`BtAudioPolicy.relaxes`, Streaming → Call included) waits 2 s
  on the elapsed clock (HFP's codec-fallback retry) before it wakes the scan; every change pokes the boosts. Tests:
  `BleSmallPolicyTest` (`BtAudioState.of`), `BtAudioPolicyTest`; the signals themselves are device-verified.

## Adding an entry

A new decision about this plane gets a bullet here — the symbols that trigger it, the ADR, and the invariant in a
sentence or two — never a bullet in `AGENTS.md`. A symbol listed nowhere is not exempt: its KDoc often carries the
incident that shaped it (`BleAdvertiser`, `BleScanner`, `BluetoothMeshTransport.registerAvailability`).
