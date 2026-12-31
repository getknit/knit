# Crypto plane — which decision governs which symbol

The symbol → ADR routing for Knit's end-to-end crypto: the DM epoch ratchet and the group sender-key ratchet
(`mesh/crypto/ratchet/`, `data/ratchet/`), the envelope, sealing and signing (`mesh/crypto/` outside `scope/`),
session resets, group seeds and the roster they are sealed to (`mesh/PendingGroupKeys.kt`, the seed and roster
paths of `InboundPipeline` and `MeshManager`), and the intro answer (`mesh/IntroSync.kt`). The `crypto-owner`
reads it before it writes and the `crypto-reviewer` before it judges (both in `.agents/personas/`); `AGENTS.md`
points here instead of carrying these lines. Each entry names the symbols that trigger it, the ADRs to read
(`.agents/memory/decisions.md` maps an id to its file, amendments included) and, where there is one, the section of
`docs/FORWARD_SECRECY_RATCHET.md` (FSR) or `docs/GROUP_FORWARD_SECRECY.md` (GFS) that is the normative spec. The
mechanism in prose is `.agents/context/e2e-encryption.md`. An entry is an index into its ADRs, not a substitute:
where they disagree, the ADR wins and the entry is fixed.

Crypto-adjacent routing that lives in another subsystem's file under `.agents/context/` (`storage.md`, `spool.md`,
`contacts.md`, `blobs.md`), because that subsystem owns it: at-rest secrets (`data/crypto/`
— `DatabaseKey`, `SqlCipherKey`, `KeystoreSecret`, `IdentityKeyStore`'s load and mint; ADRs 2026-09.uzkm,
2026-10.47rw), the spool plane's scope crypto (`mesh/crypto/scope/`, `docs/SPOOL_PROTOCOL.md`), backup and restore
(ADR 2026-09.6mj7 — the reset set it hands this plane is qerd's, below), clone detection (2026-09.ypcc), the
carrier's kept profiles and key serving (`KeyExchange`, 2026-09.g64k), attachment identities (2026-10.mptm), the
✓✓'s way home (`AckSync`'s ride hold, 2026-09.y5f3), and `XeddsaVerify`, which checks Meshtastic signatures for the
LoRa plane (2026-09.ggq4).

## Entries

- **Before adding a rule to `RatchetEngine.resolveSession` / `resolveRace`, a reset or re-root path, or the pqxdh
  contract's §7 to §9:** READ ADR 2026-12.p57z (Accepted 2026-12-08, gate 1). For a pair in the session set (entered
  when this phone's post-quantum is on and the peer's ML-DSA key is pinned or a v4 init from it has opened here; once
  entered it stays, contract §1, revision 24), its rules are the law. For every other pair, FSR §7 and the pqxdh arms
  a classical pair reaches stay the law, frozen.

- **When touching `CryptoScheme`, `EncEnvelope.v`, `Protocol.CAP_RATCHET` / `CAP_CRYPTO_V3`, `RatchetCrypto.messageNonce`,
  `MessageContentV2`, `MessageCrypto`, or `InboundPipeline.verifyInbound` / `canCarry`:** READ ADR 005, ADR 016,
  ADR 059, FSR §5 and `docs/WIRE_COMPAT.md`. One Ed25519 signature authenticates every flooded frame, verified
  byte-exact over the received `signed` bytes before any decrypt; the one unsigned `WireEnvelope` shape is v3's live-link tick
  (`relay = false`, DM-form chat to us from a pinned sender), checked before the plaintext branch and the exists-gate,
  delivered only if it opens as a `CTL_RECEIPT`, and never fed to the reset heuristic. The scheme is chosen per peer
  from the pinned profile's bits; v3 sends `nonce` and `keys` empty, never absent, because `canCarry` decodes the
  payload and every fielded build must still carry the frame. Resets, seeds and the group form stay v2. Inbound v1 is
  accepted forever. A changed byte is a vectors change (`vectors/README.md`, `KNIT_WRITE_VECTORS=1`).
- **When touching `decryptAndDeliver` / `decryptAndDeliverV2`, the pre-decrypt exists-gate, `peekOpen` /
  `commitOpen`, `SessionTransactor`, the `ratchetMutex` qualifier, or any `locked()` block in `RatchetSessions` /
  `GroupRatchetSessions`:** READ ADR 016, ADR 017 and `SessionTransactor`'s KDoc (commit 051284eb). Decrypt is
  two-phase — a lock-free peek decides (moderation, the seed park), then a re-open commits atomically with the message
  row — and the order is transaction outer, mutex inner, enforced inside both facades, never left to callers; one
  mutex serves both facades because seed adoption runs inside a DM commit. Deleting a used message key is safe only
  because a persisted frame never reaches decrypt again; a frame with no message row (a ctl, a tick) has no such
  gate. The gate still acks what it stops; for a DM to us that ack is bounded per era (the re-ack entry below, ADR
  2026-10.8hn6). A decrypt or verify failure never throws out of the inbound handler: `onDeliver` runs before the relay is
  scheduled. The guards are `runCatchingUnlessCancelled` (`mesh/MeshCoroutines.kt`), not `runCatching`: a caller's own
  cancellation is rethrown, never counted as `DECRYPT_FAILED` and never fed to `onRatchetFailure`, and the router runs
  an admitted delivery under `NonCancellable` so it never sees one (ADR 2026-10.f82h). `commitOpen` sets its in-memory
  stamps (`lastReplacementAt`, `confirmedAt`, `undecryptable`) only after `onOpened()` returns: a stamp ahead of a row
  write that rolls back starts a replacement floor for a frame that still opens as new.
- **When touching `RatchetEngine.touch`, `Ladder.openFresh`, `resolveSession` / `resolveRace` / `isRemnantOf` /
  `remnantCandidates`, `peerInitEphPub`, `allowReplacement`, `REPLACEMENT_MIN_INTERVAL_MS` /
  `RESET_REPLACEMENT_MIN_INTERVAL_MS` / `RatchetSessions.resetFloorMs`, or `IntroSync.onPeerFrameOpened`:** READ ADR
  2026-09.pz9g, ADR 023, ADR 2026-11.sfms (draft) and FSR §7.
  The race winner is the init whose initiator has the smaller node id, never the earlier stamp; a resolved init is
  remembered by its ephemeral, so a re-served copy is inert. A frame moves the era — DH-base adoption,
  `highestPeAcked`, an initiator's confirmation — only when it derives a fresh epoch under the active root (the ADR's
  `openNewEpoch` is today's `Ladder.openFresh`); a late race loser's root is a trailing read-only candidate that
  records nothing and is never anchored; `FLAG_RESET` is adopted or refused, never read without adoption. Whoever
  abandons a root era drops the receive state tied to it, at every site an era changes. An init is answered once
  per init, not once per peer per hour. A flagged init the floor alone refuses (`allowReplacement` false) is
  `RESET_FLOORED` only when nothing opens and its root is none we hold (sfms); the floor itself is unchanged, one
  number for the floor we apply and the one we model before we send (`resetFloorMs`, the lab's `LabLimits` knob).
  Regression: `RatchetEngineTest`'s pz9g cases, `IntroSyncTest`,
  `SessionLabTest`, `CustodyLabTest.bothSidesSendWhileApartAndMerge`.
- **When touching `RatchetEngine.initiate` / `seal`'s new-epoch base, `RatchetEngine.prekeyBase`, `SessionState.peerBasePub`,
  or what `RatchetSessions.sealDm` / `sealResetDm` pass as the peer's prekey:** READ FSR §4 and §7, and ADR 2026-09.pz9g. Every
  `pe = 0` epoch is based on the prekey its init names: the receiver resolves the base by `init.pkid`, so `initiate`
  records that prekey as the session's base until the peer contributes an epoch (`touch` adopts it over the prekey),
  and an epoch based on the peer's newer prekey was unreadable for days (#174). A row initiated before that holds no
  base and seals a new epoch only while the pinned prekey is the init's; otherwise the boundary falls back to v1.
- **When touching what `RatchetSessions.sealDm` / `sealResetDm` return when they cannot seal, `RatchetCrypto.dh` /
  `acceptsPublicKey`, `MessageCrypto.seal`'s refusal, `MeshManager.recipientBundles` / `groupRatchetEligible`, or
  `InboundPipeline.verifiedPrekey`:** READ FSR §2.1. A signature proves a peer chose a key, not that X25519 takes it
  — a low-order point verifies, and Tink throws on every DH against it. The seal facades map Tink's
  `GeneralSecurityException` (only that) to "cannot seal" (`null`, `ResetSeal.NoPrekey`) with nothing persisted, so
  every caller takes its existing fallback (v1 chat, cleartext ctl and tick, v1 group message); a prekey
  `acceptsPublicKey` refuses is never pinned (#172). A member whose identity key it refuses is skipped by the v1 wrap
  like an unknown key (`recipientBundles`, with `MessageCrypto.seal` dropping a wrap that throws as the backstop) and
  makes its groups ineligible for the ratchet, so the rest of the group still gets the post; a DM to it parks
  `pendingKey`. The pin itself stands — its signing half is valid. A throw out of a seal crashed the chat screen and
  ended the neighbour watcher; a whole-message refusal stranded every group the member was in.
- **When touching `RESET_TRIGGERING_DROPS`, `InboundPipeline.onRatchetFailure` / `isLiveEvidence` /
  `maybeRequestReset`, `RatchetSessions.RESET_DISTINCT_FRAMES` / `RESET_MIN_INTERVAL_MS` / `STRANDED_TAIL_MS`,
  `headerSane`, or a ratchet `DropReason`:** READ ADR 023, ADR 024, ADR 026, ADR 053 and ADR 2026-11.sfms (draft). The heuristic counts three
  **distinct** frame ids of `NO_SESSION`, `EPOCH_GONE` or `AEAD_FAIL` from a pinned, signature-verified sender (relay-reroot's
  rule 1 added a fourth, the stale re-root, deleted with the re-root: the session-set contract §9, revision 186), each
  from the era it would abandon (exact when we responded; when we initiated, five minutes of skew, and past 48 h of
  session age the gate opens), and fires at most once per 6 h. `DUPLICATE` and `BAD_HEADER` never trigger:
  a consumed index proves the frame already opened, and a burst of duplicates is almost always a re-send cadence
  bug (053's tick). Nor does `RATCHET_RESET_FLOORED` (the peer asked to re-root inside our floor), and while its
  frame is held a failing frame carrying the held init's ephemeral is the resetter's follow-up, gated ahead of
  `noteUndecryptable` beside `isLiveEvidence` and `retiredBase` (sfms). A reset repairs the channel, never the
  backlog.
- **When touching `RatchetSessions.retiredBase` / `isRetiredBase`, `RatchetStore.lowestLocalEpoch`, or the
  `EPOCH_GONE` half of `maybeRequestReset`:** READ ADR 2026-10.9wvr, then ADR 027. An `EPOCH_GONE` whose `pe` is
  below the lowest local epoch number we hold **and** below `highestPeAcked` is doomed and never reaches
  `noteUndecryptable`: the key went to retention behind an epoch the peer has sealed against since. A hole, a `pe`
  past our newest and `pe = 0` (the signed prekey, time-retained, #174) still count; the lowest *number* (a dead era's
  rows only lower it) and our own reset zeroing the ack keep the rule on the side of counting. Our own numbers only,
  no clock. Regression: `RatchetSessionsRetiredBaseTest`, `InboundPipelineTest`'s retired-epoch case,
  `SessionLabTest.framesSealedAgainstAnEpochTheCapRetiredNeverReset…` (responder and initiator). Accepted cost: a DM
  late behind live traffic on a cap-retired base is no longer recovered by a reset's re-seal; the cap retiring young
  epochs is the open follow-up (#180). Residue: past the 48 h escape a skewed, over-48 h custody tail failing any
  other way (`AEAD_FAIL`, `NO_SESSION`, `EPOCH_GONE` above our newest) can still re-root once per 6 h — ADR 026 is
  owed an amendment (#179).
- **When touching `RatchetDao.localEpochsNewestFirst` / `insertLocalEpoch`, the ratchet sweep, `PREV_ROOT_TTL_MS`,
  `MAX_EPOCH_*`, or a retention cap in `RatchetRepository` / `GroupRatchetRepository`:** READ ADR 027 and FSR §10 /
  GFS §10. Retention orders by mint time, never by epoch number (a reset restarts numbering at 1), and a re-minted
  number replaces the dead era's key. The convergence constants mirror custody's — 200 messages an epoch is the
  per-sender quota, 24 h the TTL, 48 h twice it — so they change together or not at all.
- **When touching the session set's pure core (`mesh/crypto/ratchet/set/`: `SessionSet` (`step`, `sendSession`,
  `declaresFirst`, `viewSession`, `trialOrder`, `migrate`, `floorHeldAhead`), `AddRules`, `StaleInitRules`, `LossRules` (`minuteEnded`, `requestReseal`,
  `declare`, `retryDue`, `retryStanding`, `countUndecryptable`), `LeaveRules` (`sweep`), `LockRules`, `SendRules`, `StepHandlers`,
  `SessionModel` / `SessionEvents`, `LossRules.armReseal`):** READ ADR 2026-12.p57z and the whole session-set contract
  (`knit-pair/orders/session-set/contract.md`, §1 to §8 and the revisions its clauses cite). The core is pure and total:
  no clock but the event's, no store, no throw but `StepBuilder.build`'s check that a standing's declared session is held
  (revision 175; a transition that breaks it is a core bug, and loaded state is repaired first); every timed event runs `LeaveRules.sweep` at its own instant first (§8's
  D4), and a caller may peek a step and re-run it on the committed set. Shared law with iOS, pinned by
  `vectors/session-set-v1.json` (never hand-edited; `SessionSetVectorTest` regenerates it under `KNIT_WRITE_VECTORS=1`).
  The model (`SessionSetModelTest`, `SessionSetWorld`) records its count in p57z's amendment of 2026-12-27; its world
  doesn't yet run revision 167's armed re-seal (`SessionEffect.ArmedReseal`), a parked follow-up that moves the figures.
  §6's burst bound reads its minute only through `LossRules.minuteEnded`: a stamp ahead of this phone's clock means the
  minute has ended once it is ahead by more than `LossRules.AHEAD_SKEW_MS` (`Protocol.MAX_FUTURE_SKEW_MS`, revisions 63 and
  67), and the 6 h floor (`LossRules.floorOpen`) reads one the same way (revisions 65 §8 and 67): a step back past the
  allowance holds neither a deferred re-seal nor a declaration, one inside it holds them at most that much longer;
  `SessionSet.floorHeldAhead` is the model's count seam, counting the holds a stamp ahead by the allowance or less makes.
  The 48 h retry reads its wait only through `LossRules.retryDue` (revision 178, §8): from `PeerSessions.retryWaitStamp`,
  the declared session's `initAt`, or `retryAt` once restarted, and a stamp ahead by more than the allowance is read as now, so a step back
  restarts the wait from the corrected clock and the retry is never due at the step, nor before this phone's clock has
  passed the declared session's `initAt` (`now > initAt`, 178 as amended), and the 6 h floor stamped with the declaration
  holds it until 6 h past that stamp: after a step back the retry falls due at the later of the restart plus 48 h and
  `initAt` plus 6 h. `retryStanding` writes the restart
  to `retryAt` in the step (persisted as `ratchet_set_peers.retryAt`), `declare` clears `retryAt` at every mint, and
  `initAt` is never rewritten (the fold's minute and the overtaken test read it as minted). Revision 62: every new flagged init draws the re-seal — applied as a loss, added
  receive-only as stale or overtaken (`AddRules`), or refused by the lock. Revision 84, (e′): an unflagged init whose
  `at` is older than the `at` of a heard loss from that peer still held (`Session.heardLoss`) is added receive-only, no
  loss, nothing re-sealed (`StaleInitRules.predatesHeardLoss`, §13's S2); flagged inits keep overtaken and the late
  window. A refunding re-seal's cause (`ResealRefund`, §11, revisions 120, 127 and 163) names one session: a heard loss's
  new session, or the session of our own declaration its confirmation ends; the spool plane frees one place for that
  session's scope alone, under one 6 h floor for both causes, and the refund lapses once that session isn't held.
  A run inside that floor (revisions 196 to 198 and 201) refunds nothing and opens a floor debt naming its session; while
  the floor runs, the spool plane records every re-seal toward the peer sealed under that session, its id and signature,
  at seal time, whatever path sealed it, and gives only those DMs that session's scope's place and, for a recorded copy,
  held or carried by custody, one push past the 8 until the floor ends (`SpoolCopies.openDebt` / `recordReseals`,
  `.agents/context/spool.md`). The radio half of a re-seal both passes miss is held for the link (#434, ADR 2026-10.dmgw's
  2026-12-29 amendment, draft; `HeldReseals`, below).
  Revision 168 (§6): a declaration is minted only on a frame id that has never gone out. `SendRules.declaresFirst` (via
  `SessionSet.declaresFirst`) is true when a re-send's §5 choice is a start the core would flag (a declaration owed, a state
  loss's, or the upgrade replacing a standing classical declaration, revision 175); `SetSealer` then answers `Outcome.DeclareFirst`
  for a `Request.resend` and mints nothing, and the facade mints the declaration in a ctl-1 frame of its own under a fresh
  id (`RatchetSessions.DeclarationFrame`, handed in by every re-send: `MeshManager.resealAndFlood` with `reRoot` false),
  in the same lock, then seals the re-send under it; the declaration floods first. A DM's first send still mints, and an
  unflagged start on a re-send stands. Why: carriers keep a re-send's first copy under its id and the peer's ✓✓ drops the
  re-send from the hold (seeds 1087 and 2196 of the capped restore case). Not a step: the vectors don't carry it, and the
  model (`SessionSetWorld`) doesn't apply it yet.
  Revision 169 (§6): a start the core would flag is a declaration's mint whatever flags it, so consent gates a first
  send's too. `SetSealer.withheldByConsent` (the one test the seal reads, after its `Tick`, on the raw context) is
  `!consented && (owed || owesStateLoss || SendRules.upgradeReplacesDeclaration(...))`, and a withheld seal reads as not
  ready: the seal goes under the standing declared session where one is held (nothing minted; with a declaration owed, the
  debt stays), and waits only while a state loss is owed with nothing declared; toward a standing classical declaration the
  upgrade is withheld and the seal goes under it. An unflagged start is never withheld. `DeclareFirst`'s own check keeps the folded context. Revision 170: the DM the user is sending
  is its own consent at its seal unless the peer is in `blockedNodeIds` (`MeshManager.sendChat` → `sealEnvelopeFor` / `sealDmRatchet`
  → `RatchetSessions.sealDmTagged`'s `userConsents`, the set path only), since Android seals it before its row exists and
  the keep set's "wrote a DM to" half reads stored rows; a ✓✓, a seed, a re-send and every other control frame read the
  keep set as it stands, and `flushPendingFor`'s row is stored already. No trace moves: consent reaches the core as
  readiness. Regression: `RatchetSessionsSetTest` (the ✓✓ and user-DM cases), `UserDmConsentLabTest`.
  Revision 175 (§5, §6, as amended): while our declaration stands it starts no init but one that replaces it.
  `SendRules.topCandidate` gives the declared session whatever the peer's prekeys are now, so a prekey move mints nothing
  and §7 never evicts or ages it (the cap and the age clock spare the send session); only the 48 h retry, the heuristic
  past its 6 h floor, the user's on-demand reset from a minute after the mint, and the upgrade of a classical declaration
  toward a peer in the keep set replace it
  (`SendRules.upgradeReplacesDeclaration`, consent-gated). `StepBuilder.build` checks that a standing's declared session is
  held on every transition; `LossRules.redeclareUnheld` runs first on loaded state, so a stored standing whose declared
  session isn't held (only a build before 175 leaves one) re-declares at once as the retry does, never tripping the check.
  `RatchetSessions.namesOwnPending` counts a ✓✓ under the standing declaration as current after a prekey move.
  The on-demand fold (revision 175 as amended, the maintainer's W1, 2026-12-18): `RatchetSessions.foldOnDemand` reads
  `SessionSet.onDemandReset` (a query: the core still has no on-demand input) on the set as the
  seal's Tick leaves it, before the readiness check. A declaration owed (`OnDemandReset.FOLD_INTO_DEBT`) takes the reset
  and nothing is sent (`ResetSeal.Declined`, `ALREADY_WENT`); a standing declared session whose `initAt` is under
  `LossRules.ON_DEMAND_FOLD_MS` (1 min) old by our clock, read as `LossRules.minuteEnded` reads the burst minute (a stamp
  ahead by up to `AHEAD_SKEW_MS` is within it, further ahead ends it), takes one ctl-1 frame under §5's choice, the
  declared session, in the caller's fresh frame id (`ResetSeal.Sealed`, `reRooted = false`); from the minute on the reset
  mints as before and replaces it. Each fold logs `on-demand reset to <peer> folds into the standing declaration <id>` or
  `… folds into the owed declaration`. The fold's seal is §5's choice, so with a classical declared session toward a kept
  peer we're ready toward it starts the upgrade, which replaces the declaration for its own reason: that seal returns
  `reRooted = true` and logs `the fold's seal started the upgrade (§5), which replaces <id>` instead. The fold came from
  Android's set soak seed 810, where a restore's declaration and the user's reset in the same step split the pair by id
  order while the reset minted. Regression: `RatchetSessionsStandingTest` (810's shape each id order, the minute's edge,
  a clock stepped back 30 s and 6 min, the debt, readiness, the upgrade once), `SessionSetLossTest`,
  `StandingDeclarationLabTest`, `RatchetSoakSetTest` seed 810.
  The decline and the held reset (revision 179, §6): `RatchetSessions.declareInSet` judges the user's on-demand reset
  first (`declinesOnDemand`), before any entry, fold or mint: toward a peer outside the keep set (`pqKept` itself, read
  before the lock; never `keptIfPinned`, whose pin test consent and every seal keep) or one with no signed prekey pinned
  (`pinnedSpk` under the lock), it declines with 179's reason and the trace line `on-demand reset to <peer> declined:
  outside the keep set` / `… no signed prekey pinned`; nothing is entered, folded, minted or owed. In production the
  no-prekey case shows up as the pipeline's `no pinned prekey id` (`ResetSend.Kind.NO_PREKEY`): `pinnedSpk` falls back to
  the caller's copy and `InboundPipeline.sendSessionResetTyped` declines first, so the facade's own line fires only for a
  direct facade caller with no copy. Past the fold, a mint
  this phone isn't post-quantum ready for declines as `DeclineKind.NOT_READY` (`ResetSend.Kind.NOT_READY`), which
  replaces the old `ALREADY_WENT` "the session set mints the declaration once it is" for this cause alone (nothing was
  owed). The caller holds it (revision 38): `InboundPipeline.sendOnDemandReset` (the only on-demand caller: the debug
  bridge's `MeshManager.forceRatchetReset`; no UI control makes one) keeps one per peer in `HeldOnDemandResets`, in
  memory (a restart drops it), with the peer's `RatchetSessions.lossMark` read before the tap; a later tap at the same
  mark adds nothing (`held already`), one at a later mark replaces the held entry (`HeldOnDemandResets.hold`). `releaseHeldOnDemandReset`
  runs at the pin (`MeshManager.afterPqPin`, last) and at the start and 60 s passes (`stepSetTimers`, after the owed
  declarations): outside the keep set, or after any loss heard from the peer or declared toward it since the tap (the
  mark moves on `LossHeard`, `DeclareLoss` and a minted declaration, `countSet`), it is dropped; ready
  (`RatchetSessions.readyToward`), it goes through `declareInSet` as a fresh tap, so the fold and the decline apply then;
  else it stays. Log lines: `holding the on-demand reset to <peer> …`, `sent the held on-demand reset to <peer>`,
  `dropped the held on-demand reset to <peer>: …`. Regression: `RatchetSessionsStandingTest` (each decline, the
  `NOT_READY` hold, the loss mark), `HeldOnDemandResetsTest`, `StandingDeclarationLabTest` (tap then pin, a heard loss,
  a tap after a heard loss, the retry, a removal, `LabNode.block`).
  Revision 167 (§6): a session that becomes live (an unflagged init added live, or our own start confirmed outside G2's
  run, a declaration a heard loss already ended included) with no §6 run of its own arms one run a minute on
  (`LossRules.armReseal`), unless one is due sooner; entry arms nothing, and nothing is armed once a run of either kind
  went in the step (`StepBuilder.ran`, or `SessionSet.step`'s `afterRun` for the port's earlier core step on the same
  frame). One due time serves both kinds (`PeerSessions.resealDueAt`, persisted in the old `resealDeferred` column, no
  new column): a loss's deferred run is due exactly `resealAt` plus the minute and is assigned, replacing a sooner arm; a
  loss's run at once clears it; an arm landing on a loss's millisecond takes the next. The sweep emits an arm's run as
  `SessionEffect.ArmedReseal`: no stamp, no refund, no seed flush in the core; the port runs it as a `Reseal`
  (`InboundPipeline.runSetReseal`) and flushes the seeds only when it has a DM to seal, by a mark tied to the request
  (`RatchetSessions.armedRequests`, by re-seal generation, in memory: a restart flushes). Why: an unmarked loss (a restore
  toward a contact newer than the backup, a lost database key) otherwise strands the peer's unacked DMs when the new
  session's id is the smaller (`ArmedResealLabTest`). The model doesn't run `ArmedReseal` yet.
  Regression: `SessionSetArmedRunTest`, `SessionSetResealRefundTest`, `SessionSetLossTest`,
  `SessionSetSendTest` and the other `set/` tests, `SessionSetModelTest` (its known failures are listed in the stage
  notes), `SessionSetVectorTest`.
- **When touching a symbol that carries the session-set contract's revisions 175 to 184 (each listed below):** READ
  ADR 2026-12.p57z's amendment for that revision, then the revision itself (`knit-pair/orders/session-set/contract.md`,
  Revisions) and the section it amends. This entry routes symbol → ADR → revision; the entries above and below carry
  the detail. Every symbol named here exists in `app/src/main` as of `058d9b5e6`.
  - **175 (§5, §6):** while our declaration stands this phone starts no init but one that replaces it: the 48 h retry,
    the heuristic past its 6 h floor, the user's on-demand reset a minute or more after the mint, or the upgrade of a
    classical declaration toward a peer in the keep set. An on-demand reset inside that minute folds into the standing
    (one ctl-1 frame under the declared session, nothing minted). A seal reads the peer's prekeys under the lock.
    `SendRules.topCandidate` / `upgradeReplacesDeclaration`, `StepBuilder.build`'s held check,
    `LossRules.redeclareUnheld` / `minuteEnded` / `ON_DEMAND_FOLD_MS`, `SessionSet.onDemandReset`,
    `OnDemandReset.FOLD_INTO_DEBT`, `RatchetSessions.foldOnDemand` / `namesOwnPending` / `pinnedPrekey` (`pinnedSpk`),
    the `STALE-SPK` line → the pure-core and seal-path entries → p57z, amendment of 2026-12-17 → revision 175.
  - **176 and 183 (§3, §10, §13, Android only):** a lost database key marks option (d)'s answered-init ids per peer
    (within 48 h before the loss, no upper bound) at the first start after it, before the restore's marks and the
    transport, with a state loss of the lost key's kind toward each peer the record names; the exception is a peer
    toward which this phone started a classical session after the loss and the peer confirmed it (`stateLostAt`).
    Under that state loss our own unconfirmed classical session, a reset the lock refused included, never becomes the
    declared session: the loss stays owed, is minted as v4 once the peer is kept and its `pqkeys` are held, never
    before the accept, and a heard loss leaves it owed. Toward a peer the record doesn't name, the heuristic applies.
    `DatabaseLossMark` (`knit.db.lost` under `noBackupFilesDir`, recorded by `DatabaseKey.wipeDatabase` before the
    delete), `MeshManager.markLostKeyIfPending` (the mark cleared after the commit; a failed write retries at the next
    start), `LostDatabaseKey.marks`, `RatchetSessions.markAnsweredBeforeLoss` / `entryFor`'s `lostKeyOnly`,
    `SessionSetEntry.of`'s `ownResetDeclares`, `SessionSetStore.markAnswered` / `lostKeyMark`,
    `SessionSetRestoredEntity.lostKey` (v48, unreleased; `countSetRestored` and `restoredMark` count both kinds).
    Regression: `LostDatabaseKeyTest`, `RatchetSessionsSetTest`'s `revision176…` / `revision183…`,
    `SessionSetRepositoryTest`, `DatabaseKeyRecoveryTest`, `MeshManagerTest`'s `aLostDatabaseKey…`,
    `LostDatabaseKeyLabTest`, `LostDatabaseKeyOrderLabTest` (the order where the peer's ✓✓ arrive before its answered
    init, in three shapes and both id orders), `RatchetSoakSetTest`. Measured alternatives (revision 183): the mark
    alone, and dropping our own reset's floor at entry, each left a shape dark; reverting 176 was not chosen because
    it lost a DM for good in the one-DM shape (4 of 21 runs), failed 176's lab and brought back the soak's re-adds →
    the answered-init entry → p57z, amendments of 2026-12-17 and 2026-12-21 → revisions 176 and 183.
  - **184 (§8, both ports; Android built, iOS after the Android handoff):** for the answered record's caps, an entry
    stamped ahead of this phone's clock ranks as if stamped now, and of two that rank alike the one written last is
    kept; reading is unchanged. Under a lost key this is §8's one exception to "never adds one": an entry kept longer
    can add one declaration, after the accept, toward a peer this phone really answered.
    `IdentityKeyStore.boundAnswered` (the record kept in write order) → the answered-init entry → p57z, amendment of
    2026-12-22 → revision 184. Regression: `IdentityKeyStoreAnsweredTest`'s `revision184…` cases.
  - **177 (§8):** a held ✓✓ toward a set peer survives a restart; held ✓✓ are bounded per author (64), across authors
    outside the keep set (128) and in all (4,096); no periodic pass attempts a seal that could be declined toward an
    author outside the keep set, while a held answer or an owed re-answer still goes under a live session. A held
    reaction is an answer. The clear-or-sealed check reads only whether the set governs the peer. A blocked peer
    receives nothing held. `HeldReceipts` (`MAX_PER_AUTHOR`, `MAX_OUTSIDE_AUTHORS`, `MAX_TOTAL`), `HeldReceiptBounds`,
    `HeldReceiptRepository` / `held_receipts`, `MessageDao.dropHeldReceiptsGone`, `MeshManager.trimHeld` /
    `flushHeldOnHeal` / `healFlushes`, `RatchetSessions.answerSessionOf`, `InboundPipeline.sendDueReAnswers` /
    `readsSealedInSet` / `dropReAnswersAtBlock`, `ReceiptRoute` → the open-path entry → p57z, amendment of 2026-12-17
    → revision 177.
  - **178 (§8, as amended):** a standing declaration whose stamp is more than the skew bound ahead restarts its 48 h
    retry from this phone's corrected clock; the retry never falls due at the step, nor before this phone's clock has
    passed the declared stamp, and the 6 h floor stamped with the declaration still holds it.
    `LossRules.retryDue` / `retryStanding` / `declare`, `PeerSessions.retryWaitStamp` / `retryAt`
    (`ratchet_set_peers.retryAt`) → the pure-core entry → p57z, amendment of 2026-12-18 → revision 178.
  - **179 (§6):** the user's on-demand reset toward a peer outside the keep set, or one with no prekey pinned, is
    declined: nothing goes, nothing waits. One toward a kept peer this phone isn't ready for is held, one per peer, and
    goes once ready; a heard loss, the 48 h retry or the peer's removal drops it. `RatchetSessions.declinesOnDemand` /
    `lossMark` / `readyToward`, `DeclineKind.NOT_READY`, `HeldOnDemandResets`, `InboundPipeline.sendOnDemandReset` /
    `releaseHeldOnDemandReset` → the pure-core entry's on-demand paragraph and the seal-path entry → p57z, amendment
    of 2026-12-18 → revision 179.
  - **180 (§4):** what a block hides stays hidden. `blocked_frames`, `mesh/BlockedFrames` (`recordAtGate`,
    `recordBeforeUnblock`), `InboundPipeline.heldByBlockRecord`, `DropReason.BLOCK_RECORDED`,
    `MessageRepository.writePendingBlocked`, `SettingsStore`'s `beforeUnblock` → the `blocked_frames` entry → ADR
    2026-09.bts9's amendment of 2026-12-18 and p57z's of the same day → revision 180.
  - **181 and 182 (§6):** a heard loss leaves every owed declaration owed, whatever its cause (the heuristic's, the
    48 h retry's, the lock's), including one made while a minted state-loss standing stood. The debt keeps its cause
    and its stamps, the 6 h floor's and the retry's included, and its init is minted once this phone is ready;
    everything else a heard loss does is unchanged: live sessions go receive-only, the standing ends, the heuristic's
    count empties (revision 181). Revision 182 amends it from Android's code: a lock declaration made while this phone
    isn't ready is owed like any other (revision 28), so the heard loss leaves it owed too; a lock refusal the 6 h floor
    holds still declares nothing then. 181's "(k) debt" is a heuristic or retry debt made during a minted state-loss
    standing (the core has had no (k) since revision 22), and revision 12's gap-held refusals have nothing to apply to.
    Together they replace revision 7's clearing. `LossRules.retireLive` keeps `PeerSessions.owedDeclaration` (only our
    flagged start clears it, per its KDoc), with `lossDeclaredAt` and `retryAt` untouched; no new symbol, input, column
    or constant. Regression: `SessionSetLossTest`'s `revision 181 - …` and `revision 182 - …` cases and
    `an owed declaration covers a refusal until our flagged start mints it, and a heard loss leaves it owed` → the
    pure-core entry → p57z, amendment of 2026-12-21 → revisions 181 and 182.
- **When touching the session set's relay unit (`mesh/crypto/ratchet/set/RelayUnit.kt`: `RelayUnitRule`,
  `RelayUnit.REVISION_118`, `RelayUnit.ownStart`; `RatchetSessions`' `relayUnit`; the open order, `PeerSessions.openSeq` /
  `Session.lastOpenSeq` and `LeaveRules.noteOpen`):** READ the session-set contract's §11 (revisions 102, 104, 108, 111
  and 114 to 118; `knit-pair/orders/session-set/contract.md`) and §5. The unit is the scopes a phone keeps for a set peer
  ahead of every peer's other scopes under a relay's cap, member by member, anchor first. Main's rule (revisions 116 to
  118): the anchor is the session, not `ownStart` (our own pending session, or the declared one while the declaration
  stands), with the highest `lastOpenSeq`, else the first such in add order (`PeerSessions.sessions`, persisted as
  `position`; after a §10 migration the current root before the previous); then `SessionSet.viewSession` when it differs.
  The open order is this phone's own count of first opens under held sessions toward the peer, stepped in the core's
  `FrameOpened` (a migrated previous root's drain aside), persisted with the set (`openSeq` / `lastOpenSeq`, DB v48),
  null at §10's entry and after a wipe, never seeded from a clock; §13: a late first open under an older session moves
  the anchor back. The trace vectors don't carry it. The export takes its rule as `RatchetSessions`' `relayUnit`. The
  test-only controls (revision 104's oldest by add order, revision 101's single slot, iOS's newest-peer-`sentAt` anchor,
  the unit of three, each also with an exclusion of our own never-answered receive-only sessions) live in
  `SessionSetRelayUnits.kt`. A classical phone's unit is its live root, or P9b's pair while its own unanswered reset rides
  (the replaced root first); its own unanswered root that is no reset exports nothing. Regression: `RelayUnitTest`,
  `SessionSetRelayUnitTest` (iOS's 16 hand sequences and one from crypto review, each rule's disjoint steps pinned; the
  control above 0), `SessionSetRepositoryTest`'s round trip, and the seeded model's report-only tally per rule
  (`RelayUnitObserver`, `ModelStats.units` / `UnitTally`, by cause).
- **When touching the session set's tables (`ratchet_set_peers`, `ratchet_set_sessions`, `ratchet_set_dropped`,
  `ratchet_set_local_epochs`; `data/ratchet/SessionSetEntities.kt`, `SessionSetRows`, DB v48), `SessionSetStore` /
  `SessionSetRecord` / `SessionKeys`, `RatchetRepository.storeSet` / `sweepSetLocalEpochs` /
  `markSetLocalEpochsSuperseded`, or the receive rows' `ekFingerprint`:** READ ADR 2026-12.p57z and the session-set
  contract's §2, §4, §7 and §10 (`knit-pair/orders/session-set/contract.md`, revisions 21 to 32). A peer's record
  persists whole, the core's `PeerSessions` with each session's keys, and a restart clears none of it (revision 31);
  the record's existence is §1's membership. A session that leaves takes its keys, its local epochs and its root's
  receive rows (shape 3). The dropped list keeps the order its entries joined, which the cap of 32 evicts by (revision
  30). A set session's local epochs rank by this phone's mint sequence (`mintSeq`, never the number or the clock); one
  outside its session's newest three retires 48 h after its supersession (the first frame opened here sealed against a
  newer epoch of the session, first stamp stands), at 30 days from its mint, or past the session's cap of 16; no
  acked-past rule and no drain pause; the mint order is per session (revision 34), and §10's copies go through
  `insertSetLocalEpochs`, sorted by their classical mint time. A fresh epoch commits in the same transaction as the
  `storeSet` holding its session (or rides it), since the sweep deletes a session-less epoch. Classical rows keep ADR
  027's rule (#397). The fingerprint is the peer's `ek` bytes and part of each receive row's and skipped key's key
  (revision 34), so two eras' rows for one number under one root coexist; the empty blob `RatchetEngine.ANY_EK` is
  "any key" on every classical row and every pre-entry row but the one §10 re-keys from `peerBasePub` (revision 24),
  and set lookups read the exact key, then the sentinel. Storage bounds (revisions 33, 35, 36), set and classical
  alike: 600 skipped keys and 1,024 receive chains per root tag as stored, 2,400 skipped keys per peer, 4,000 across
  the table at the sweep, largest peer first. All four tables are `BackupTables.TRANSIENT`. Regression:
  `SessionSetRepositoryTest`, `KnitDatabaseMigrationTest`'s 47 → 48 and 41 → 48, `BackupTablesTest`.
- **When touching the session set's open path (`RatchetSessions.peekOpen` / `commitOpen`'s set branch, `commitSet`,
  `commitSetFailure`, `enterOnFailure`, `enterOnV1Dm`, `goesToSet`, `admitted`, `isInSet`, `debugSet`; `SessionSetPath.kt`: `SetOpener`, `SessionSetEntry`,
  `frameKey`; `RatchetEngine.openSession` / `rootOf`, `OpenDelta.fresh` / `openedFingerprint`;
  `SessionSetStore.applySetOpen` / `classicalLocalEpochs`; `InboundPipeline.onSetFailure` / `goesToSet` / `applySetEffects` /
  `refusesV1Dm` / `enterOnOpenedV1Dm`, `RatchetEngine.OpenContext.heldRootsOnly`,
  `MeshManager.resealSetDmsTo` / `restoreStateLost`, `RatchetSessions.stepSetTimers` / `setResealRan`,
  `SessionSetRecord.resealOwed`; `RatchetSessions.setEffects` / `SetEffects`, `InboundPipeline.applySealedSetEffects` /
  `onPeerAccepted` / `runOwedReseal` / `readsSealedInSet`, `RatchetSessions.beginResealRun`'s `respectBackOffAt`,
  `AnswerSeal.Withheld`, `SetSealer.Outcome.Waits.byConsent`, `MeshManager.enteredKeepSet` / `sendWhatWaitedOnConsent` /
  `waitingInKeepSet` / `enteringByDm` / `flushWithheldTicks`, `InboundPipeline.holdUnsealedInSet`, `HeldReceipts`, `HeldReceiptBounds`,
  `HeldReceiptRepository` / `held_receipts`, `HeldReactions`, `ReceiptRoute`, `KeepSetEntry.entered`):**
  READ ADR 2026-12.p57z and the session-set contract's §1, §3, §4, §6 and §10
  (revisions 24 to 46), then stage 2's order, step 2. One applier (`applySetEffects`) for every input that steps the core (revisions 142 and 143, §8): an open, a failure or
  refusal, the minute pass, a seal (its sending effects leave by `setEffects` after the lock, collected from the mesh's
  start), and an accept, which mints an owed declaration at once. Revision 173: the same act sends what waited on the
  peer's consent, as its next `pqkeys` would: the acceptance pass narrows revision 146's diff (the newly added, a newly
  accepted group's co-members, `coMembersAndUnblocked`) to the peers that just entered the keep set (`enteredKeepSet`:
  kept now, and not kept under the previous pass's inputs), and for each, after
  the declarations, runs `flushPendingFor` (one at a time, so a pin's flush and an accept's never seal a row twice), the
  held ✓✓ and reactions (`flushHeldReactions`) and an owed re-seal (`runOwedReseal`, under a failed run's back-off,
  read as the run is marked; `flushPendingFor` under one of 64 striped locks). The same flush runs at the first acceptance pass after a start, toward every kept peer
  something waits toward (`waitingInKeepSet`: a change made while stopped), and after the user's DM that
  brings its peer in (`enteringByDm`: a reply to a request). Revision 174: toward a set peer that reads sealed receipts
  (`InboundPipeline.readsSealedInSet`) no ✓✓ falls back to the cleartext receipt (such a peer drops a cleartext answer from a sealing
  peer). A first delivery's ✓✓ that didn't seal (consent withheld its start, or not ready) is held as a non-answer
  (`holdUnsealedInSet` → `holdWithheldTick`) and goes at the entry, or at a heal, as a delivery tick that may carry the
  flagged start (`flushWithheldTicks`); an answer that didn't seal is held as a decline. A gated ctl's seal reports a
  consent-withheld start as `AnswerSeal.Withheld` (`SetSealer.Outcome.Waits.byConsent`), which its callers treat as
  CannotSeal. FSR §7's pairs keep the cleartext fallback; AckSync's group and room ticks keep their cleartext entries.
  Which hold is `ReceiptRoute`'s pure rule, keyed on the set store alone (`readsSealedInSet`; an unreadable standing reads
  as in the set, so the ✓✓ is held). Every held ✓✓ lives in one store (`HeldReceipts`, revision 177): a first delivery's
  (consent's) and an answer, each with its first-delivery mark, a per-id fault mark and the time held, in memory and
  written through per author to `held_receipts` (`HeldReceiptRepository`, v48, `BackupTables.TRANSIENT`), read back at the
  start before anything inbound, never written until that read succeeds. A row whose DM row is gone, or whose id
  `blocked_frames` names, is never read back, and the write never takes a recorded id; a delete takes its held ids in its own write
  (`MessageDao.dropHeldReceiptsGone`, then `MessageRepository.heldReceiptsDropped`). Bounded (`HeldReceiptBounds`, iOS's
  `evictedHeldAcks`): 64 per author; 128 authors outside the keep set, the one held longest going whole (never a kept one;
  an evicted stranger's ✓✓ is lost if accepted later); 4,096 in all, the largest outside holder losing its oldest, or the
  largest holder whoever it is while the keep set can't be read. An author whose request thread the retention sweep drops
  leaves with it. `HeldReactions` keeps its own budget of 128 peers outside the keep set. The outside count is read only
  at a trim (`HeldReceipts.overBound`, `MeshManager.trimHeld`) and can only be overstated: an author held during the trim's
  keep-set read, one that left the keep set since (`noLongerKept`, or `forgetKept` on any group route out of it:
  `watchGroupRosters`, a group no longer accepted), and every author the last read didn't keep while the keep set can't be
  read, count as outside; a trim that couldn't read it, or whose read a keep-set move overtook, promotes no one, and the
  60 s pass trims again (`keepSetUnread`).
  A blocked peer receives nothing held
  (`HeldReceipts`, `flushHeldReactions`, `dropReAnswersAtBlock`).
  A heal or a root move flushes the first-delivery holds for kept peers only. Revision 177's
  pass clause: no periodic pass attempts a seal that could be declined toward an outside author. The heal
  (`flushHeldOnHeal`) and the re-answer pacer (`InboundPipeline.sendDueReAnswers`) seal an outside author's held answers,
  reactions and owed re-answers only when `answerSessionOf` finds a live session (`healFlushes`: a peer the set doesn't
  govern is flushed at the heal as before the set); an open still releases them per open (`rootChanges`). Each peer of a
  held flush is guarded alone, and the heal's flush under `runRound`; a due re-answer batch whose gate read throws is
  given back, owed. A ✓✓ held on a failed set read (the id's fault mark, from `readsSealedInSet`) is read again at
  the 60 s pass and, for a peer the set doesn't govern, released by today's classical path, those ids alone (`releaseOutsideSet`; a
  first delivery's ✓✓ that can't seal goes in the clear to a non-set reader, `sealWithheldChunk`). The 60 s pass (`flushHeldTicksNowLive`) flushes held ✓✓ and held reactions for every
  peer with a live answer session: a confirmation moves no root, so a reaction held while our declaration was pending
  waited for a heal before. A run the core fires fresh starts on its input whatever
  back-off a failed run left; the back-off holds only the pass's retry of an owed run. A peer with set rows opens every frame through the core: an init
  names a held session by its alias, then by the id of the root it derives (held or dropped), and only one that names
  neither meets the lock, keyed by that root id (revision 45), else §3 adds it — only with the frame that opened under
  it; a key agreement that throws counts nothing (revision 43); a frame with no init is tried across the held sessions in `SessionSet.trialOrder`, each on its own
  root with the receive rows of the header's `ek`, then the sentinel. The core's step is applied on commit only, and a
  failure is stepped by `commitSetFailure` under the lock (never FSR §7's heuristic, era gates or downgrade path). §10's
  entry commits with the v4 init that opened, whoever sent it (revision 46: consent gates what this phone sends —
  seals, answers, a declaration's mint, scope exports — not entry), with `stateLost` from the restore hold or a still
  armed dgj2 anchor, and our own pending flagged reset migrated as the declared session (revision 41). A failed v4 init
  leaves the §7 row as it was. A re-seal the core asks for is persisted with its step (`resealOwed`) and cleared once it
  ran; the 60 s tick and the start step every set peer (`Tick`, `Restarted`). The supersession stamp runs after the commit, for the
  session opened under, from `pe` when the frame's `ek` is the row's era (fresh or exact, never the sentinel). A
  consumed skipped key is deleted under its stored fingerprint. A set peer's signed frame that didn't open — the lock's
  refusal, a miss under every held session, an answered init's entry — is reopened at the router, so the peer's re-seal of
  its id after a declared loss opens (§4, revision 58). The lock's v1 half (`refusesV1Dm`) drops and counts every v1 DM
  from a kept, pinned peer, and only one dated at or after the pin less `MAX_FUTURE_SKEW_MS` reaches `enterOnV1Dm` and
  declares (revision 60). A locked peer's signed classical init has no such bound: it enters and steps the lock whatever
  its date (revision 191, which withdrew revision 188's pin-time bound: it dropped a genuine classical DM sealed before
  the pin and declared nothing, so nothing brought it back; a frame already opened is `DUPLICATE` and enters nothing, and
  the 6 h floor and the 48 h per-init-id record allow one declaration per kept peer). **Entry by durable evidence** (§1, revision 57; the supervisor's rulings on the design pass): a
  peer §1 admits with no set rows yet (`admitted`: its ML-DSA key pinned, kept or not, or its §7 row holding a v4 root
  the peer started; our own v4 root and a draining `prevRoot` never count; never reads `pqOn()`, while `admitsAtSeal`
  adds it) enters at its first signed frame carrying an init of any kind (`setPathFor`'s `Entering.byEvidence`, judged on
  the migrated record in the frame's own `locked{}` unit before §3) and at its first signed v1 DM past the pin
  (`enterOnV1Dm`, refused for a kept peer, or after a pinned stranger's v1 DM opened, `enterOnOpenedV1Dm`: it still
  delivers, pqxdh revision 10). An open commits the entry with the frame (`commitSet`); a failure commits it with the
  core's failure step (`commitSetFailure` → `enterOnFailure`), the lock's declaration owed with its 6 h floor stamp whatever
  the group-only budget holds, and not at all for a `DUPLICATE` trial (a bad header steps nothing and still enters). The pipeline sends
  such a failure to the set by `goesToSet` (member, or signed with an init and admitted), from `onRatchetFailure` and
  `countSetMiss`. An unsigned frame never enters; from an admitted peer its init opens in §7 under the roots held alone
  (`contextFor`'s `heldRootsOnly`: the anchor or `derivesPrevRoot`, else `NO_SESSION`, revisions 58 and 60), and a
  classical pair's unsigned path is unchanged. Regression: `RatchetSessionsSetTest`'s `aClassicalInitFromAPeerWhoseV4RootWeAnsweredEntersByEvidence`,
  `anAdmittedPeersUnsignedInitOpensOnlyUnderTheRootsHeld`, `aSignedDuplicateFromAnAdmittedPeerEntersNothing`,
  `aClassicalPairsUnsignedPathIsUnchanged`, `aLockedPeersClassicalInitEntersWithTheRefusalStepped`,
  `aLockRefusalAtEntryIsRecordedWhateverTheBudget`; `RatchetEnginePqTest`'s held-roots-only cases;
  `SetEntryByEvidenceLabTest`;
  `SetRestoreAnchorLabTest.aRestoredPhonesFirstFrameFromALockedPeerIsAClassicalInit`.
  **The group-only budget is drawn at the mint** (pqxdh revision 16's budget; the session-set contract's revisions 189 and
  190, a merge blocker): the lock's step (`stepSet`, `enterOnFailure`) records the owed declaration and its 6 h floor stamp
  and draws nothing. The budget (`RatchetSessions`' `groupOnlyBudget`, a `PqResetBudget` of `GROUP_ONLY_RESETS_PER_HOUR`,
  in memory) is checked inside the unit of whichever set seal carries the declaration — a DM, a tick, a seed DM, a
  re-send's declare-first or the ctl-1 mint — through `SendContext.lockDebtMints` (`sealContext`, for a peer
  `drawsOnBudget`: pinned, and, only while `SessionSetStore.owedDeclaration` reads the lock's debt, `drawsOnGroupBudget`,
  its DM not accepted, read before the lock; with no debt seen it is `Draw.UNREAD`, which holds a debt that appears in
  between for that seal). A seal whose flagged start mints the lock's own debt (`SetSealer.Outcome.Sealed.lockDebtMinted`,
  from `LockRules.mintsLockDebt`: owed, nothing standing, a free token) reserves the token inside its unit under the mutex
  (`noteSealed` → `PqResetBudget.reserve`, listed in `locked`'s `budgetReservations`), which `available` counts at once,
  and `locked` commits it once the unit committed or releases it on a rollback: exact, so two units racing the last
  token mint once (the review of revision 189's build; revision 190's overshoot bound stands, and `PqResetBudget.commit`
  inserts in stamp order, since units commit in any order). A unit nested in a caller's own transaction commits its
  reservation when it returns, even if the outer one rolls back: accepted, it errs to the cap's safe side. Paired
  (revision 192): only a lock declaration's mint draws a token (a standing's, a state loss's or the user's on-demand
  mint draws none, even one covering a lock's debt), and the periodic pass (`declarationsDue`) walks owed declarations of every kind
  oldest first, by floor stamp (`lossDeclaredAt`), then by id, a stamp-less debt first: in that pass a fork's new debt
  queues behind an older legitimate one. A trigger (link-up, fresh pin, group accept: `declarationDue`) may mint at once,
  out of that order (revision 193); a fork timing its link-ups can take each hour's tokens ahead of an older honest lock
  debt, a known limit no worse than before revision 189. Regression: `RatchetSessionsSetTest.owedDeclarationsAreWalkedOldestFirstWhateverTheirCause`.
  With the budget empty `LossRules.owesMint` reads the lock's debt as absent: the seal goes out unflagged, as with no
  debt, and the debt stays owed; the ctl-1 mint declines as `DeclineKind.BUDGET_SPENT` (`ResetSend.Kind.BUDGET_SPENT`,
  which a restore hold re-holds on its bounded back-off as `NO_PREKEY`), and `declarationsDue` skips it until a token is
  free. No refund, no new clock. A lock's debt toward a peer that left the keep set is dropped by the 60 s pass and the
  start (`dropLockDebtsOutsideKeepSet` → `SessionSet.dropLockDebt`), its floor stamp kept. Any other debt (a state loss,
  the heuristic, the retry) mints whatever the budget. Regression: `RatchetSessionsSetTest`'s
  `aGroupOnlyLockRefusalWhileNotReadyDrawsNoToken`, `aDmToAGroupOnlyPeerWithTheBudgetSpentGoesUnflaggedAndTheDeclarationFollows`,
  `aLockDebtIsDroppedWhenThePeerLeavesTheKeepSet`, `twoUnitsRacingTheLastGroupOnlyTokenMintOnce`,
  `aStandingMintCoveringALockDebtWithTheBudgetEmptySpendsNothing`; `PqResetBudgetTest`; `SessionSetSendTest`'s held-debt
  and lock-mint cases; `SessionSetLossTest`'s `dropLockDebt` case;
  `MaliciousForkLabTest.forksAliceIsNotReadyTowardLeaveTheGroupOnlyBudgetWhole`,
  `aSetContactsRefusalPastTheSpentBudgetDeclaresAtOnce` and `aLegitimatePeersHeldDeclarationGoesAheadOfNewerForkDebts`. A set peer's open reads our epoch privs from that session's own local epochs, then the
  classical `ratchet_local_epochs` (a root §7 evicted can come back as a set session with none copied); a session's first
  set epoch is numbered past every classical epoch held, so it never shadows one (`SetSealer`'s `epochFloor`, seed 9083);
  no classical start, reset or re-root goes to a set
  peer. Regression: `RatchetSessionsSetTest`, `SessionSetEntryTest`,
  `InboundPipelineTest.aSetPeers…` / `aSetMembers…` / `anAnsweredInitsEntryReopensItsId`.
- **When touching the session set's seal path (`SessionSetPath.kt`'s `SetSealer` / `SessionSetRecord.after`;
  `RatchetSessions.setForSeal` / `entryFor` / `sealSetUnderLock` / `sealContext` / `pinnedSpk` / `pinnedPrekey` (`pinnedPrekeyOf`) / `setView` / `setExport` /
  `declareInSet` / `declinesOnDemand` / `mintDeclaration` / `declarationsDue`, `lossMark`, `readyToward`, `DeclineKind.NOT_READY`, `HeldOnDemandResets`, `InboundPipeline.sendOnDemandReset` / `releaseHeldOnDemandReset`, `ResetCause.OWED_DECLARATION`, `AnswerSeal.NotSent`, `SetCounter` and `onSetCounted`,
  `pqOn`; `InboundPipeline.mintOwedDeclaration`; `MeshManager`'s `TickSeal.NotSent` / `TickSent.NOT_SENT` and
  `v1Barred`; `MeshMetrics.onSessionSet`):** READ ADR 2026-12.p57z and the session-set contract's §1, §5, §6, §10 and
  §12 (revisions 41, 46, 47, 49, 51, 52 and 59), then stage 2's order, step 3. Every seal toward a set peer — a DM, a
  ctl, a seed, an answer, a reset — reads the core's send decision under the lock, after a `Tick` at its instant:
  `Seal(id)` seals under that session's own key state, chain and local epochs (`ratchet_set_local_epochs`, never
  `ratchet_local_epochs`) and steps `Sealed`, all in one `storeSet`; `Start` mints only a v4 init (§1), fed back as
  `Started`, flagged while a declaration stands or is owed; `Wait` seals nothing and the DM waits (`v1Barred` bars its v1
  wrap); `NotSent` (a confirmed-only frame, the live-link tick that may go unsigned, a walkie chunk, with no live session)
  seals and holds nothing — `AnswerSeal.NotSent`, `TickSeal.NotSent`: no held tick, no cleartext or compact copy (revision
  52); an answer (a ✓✓, the LoRa compact copy's too) is held instead (`AnswerSeal.Declined`, revision 65 §5) and sealed
  once a session is a candidate. Answering a sealed-again DM (revision 66 §4): a set peer's copy of a DM this phone holds
  draws its ✓✓ again only when the ratchet opens it as a fresh seal (`InboundPipeline.answerIfSealedAgain` /
  `stepSealedAgain`; DUPLICATE or no held session draws nothing), at every layer that sees it — the router's dedup
  (`MeshRouter.onDuplicate` → `MeshManager.queueSeenCopy`, one worker, a queue of 64 → `InboundPipeline.checkSeenCopy`:
  only DMs to this phone's id, cached at the worker's start; the cheap reads, then the memo, then the sender's
  signature, then the ratchet; the memo keeps a forged signature, keys gone and a spent seal by id and whole signature,
  keyed on SHA-256 of signature and signed bytes together, never the signature alone or a 32-bit hash, 1,024 kept,
  evicting), `alreadyDelivered`'s exists gate and `loraDirectCopyTaken`'s marked row,
  never 8hn6's ledger and never a compact copy. An exact copy (DUPLICATE) draws its ✓✓ again only once our own ✓✓
  for it is no longer live (revision 72: 8hn6's `answeredInEra`, so the flood's immediate duplicate draws and records
  nothing), then at most once per id per this phone's send session (revision 69: `AnsweredCopies`, per peer, keyed on
  `RatchetSessions.answerSessionOf`, §5's first live session, nothing recorded with none live; 1,024 ids a peer, in
  memory, refusing that peer when full; a new send session clears the peer's ids). §4's binding (revision 68, `holdsDmId`, or the deleted record through `heldOrDeleted`): a DM to us, never a
  group frame, whose held row is the sender's in our one-to-one thread. One frame of at most 12 ids per peer per 60 s,
  the minute's later ids owed to one frame at its end (`ReAnswerPacer`; the 60 s pass), no age limit; owed ids persist
  in `ratchet_set_peers.reAnswersOwed` (outside `PeerSessions`, written in the open's commit, given back at a start,
  re-owed when a send throws) and go with their message: every `MessageRepository` delete and retention trim drops
  them in its own write transaction (revision 69) and tells the pacer (`owedReAnswersDropped` →
  `InboundPipeline.forgetReAnswers`); a batch keeps only rows still held before it is sealed, and a peer
  deleted or out of the set is dropped at the 60 s pass (revision 72).
  A blocked peer receives nothing held
  (`InboundPipeline.dropReAnswersAtBlock`, `stepSealedAgain`'s `owes`, `runSetResealOnce`, `sendWhatWaitedOnTheBlock`).
  Revision 77 §1: toward a peer §1 admits with no set
  rows, FSR §7's count of three enters it and steps the core's owe (`RatchetSessions.oweUnreadableOnEntry` →
  `SessionSet.oweUnreadable` → `LossRules.oweUnreadable`: the member heuristic's guards, the 6 h floor stamped), minted
  at once when ready or by the 60 s pass; a function beside `SessionSet.step` until the trace that uses it adds the
  `SessionEvent` member (the vector test's encoder is exhaustive). A heard loss and
  G2 re-seal every unacked DM, no window (`MeshManager.resealSetDmsTo`, revision 64). Every frame under our
  own declared session carries `FLAG_RESET` while its init rides, from entry on (revision 41). Consent folds into
  readiness (revisions 46 and 169): toward a pinned peer outside the keep set no flagged start is made
  (`SetSealer.withheldByConsent`), an owed declaration included; the user's own DM is its consent (revision 170). Consent
  gates a mint, never a seal under a session that is already a candidate (revision 175).
  The peer's prekeys a seal decides on are read under the lock (§5, revision 175): the KEM prekey through `pqPeer`, the
  signed prekey through `pinnedPrekey` (`pinnedSpk`), which wins over the caller's copy of the peer's row read before the
  lock (`MeshManager.ratchetPrekeyOf`) for both the candidacy and a minted init's key, and logs `STALE-SPK toward …` when
  the two differ. A seal that waited behind a profile pin once compared the old signed prekey, found our pending session
  no candidate and minted on (old signed prekey, new KEM prekey). §13 keeps the one edge left: a seal between the peer's
  `pqkeys` pin and its profile pin, outside a standing, mints once more, and the peer opens it. Regression:
  `RatchetSessionsStandingTest.aSealReadsThePeersSignedPrekeyAsPinnedUnderTheLock`.
  A seal enters a peer §1 admits (post-quantum on, and its ML-DSA key pinned or its §7 row's root a v4 one it started)
  in the seal's unit; the migrated session takes the row's send chain and the row keeps none. An owed declaration is
  minted at once on its step, or by the 60 s pass once ready, as `CTL_SESSION_RESET` in a frame of its own
  (`ResetCause.OWED_DECLARATION`); an on-demand reset is our own flagged start, unless it folds (revision 175 as amended,
  above); every other FSR §7 reset cause declines
  for a set peer. The classical row is never written for a set peer: every reader of it reads `setView` (the send
  session, `sendEpoch` per row for sc3w's quiet gate) and `setExport` (one `SessionScope` per held session with keys, in
  add order, marked with its place in the relay unit; the per-peer `pairwiseRoot` is the unit anchor's root; the dgj2
  restore anchor's `restoreAnchorRoot` is the first live session in §5's order (`SendRules.firstLive`), null while our
  standing holds (a declaration, or a state loss owed: revision 161) so the stored row stays, else the unit anchor's
  (revision 158; `MeshManager.reconcileScopeAnchors`; a move of it alone is a `RatchetSessions.anchorMoves` report, `ViewMoveKind.ANCHOR`, which the keeper takes unfiltered: the scope table holds no scope with the relays off, so a keeper that asked it heard the move only at the heal); with no row stored,
  `seedAnchorRoot` writes one unarmed during a standing or with only our own start (revision 162); `confirmed`
  whether a confirmed session is held, no drain slot; exported only while `exportsSet` admits the peer, revision 113). §12's `dmSessionsAdded` / `dmSessionsDropped` / `dmLossesDeclared` /
  `dmLossesHeard` count each committed step. Regression: `RatchetSessionsSetTest`'s step-3 cases, `InboundPipelineTest`'s
  `aSetPeers…` / `aSetMembers…`, `PqSessionLabTest.aWalkieChunkWithNoLiveSessionIsDroppedAndASignedTickRidesTheDeclaration`,
  `ResealOverRelayLabTest.aDowngradeRefusedDmIsReSealedUnderTheDeclarationAndOpensOnArrival`,
  `MaliciousForkLabTest.aSetContactsRefusalPastTheSpentBudgetDeclaresAtOnce`. A set database written before step 3a (step 2's bridge, which sealed
  on the classical row) is not reconciled: no installed build ever held v48, so such a database is wiped, not migrated.
- **When touching the local signal of our own declarations (`RatchetSessions.declaredLosses` / `DeclaredLoss` /
  `DeclaredCause`, `declaredCause` / `declaredHint` / `queueDeclaredLoss`, `sealSetUnderLock`'s `declaredHint`):**
  READ ADR 2026-12.p57z (§6's declaration) and the seal-path entry above. Local and debug-facing only (a chat status line
  that is never sent): no wire, no vector, no `SessionEffect` (effects are `vectors/session-set-v1.json`'s, shared with
  iOS), and never `setEffects`, whose buffer carries re-seal debt. One event per minted declaration
  (`SetSealer.Outcome.Sealed.declared`), queued under the mutex and taken in `locked()`'s inner `finally` beside
  `takeViewMoves()`, emitted after the critical section only once the unit committed (no replay, `DROP_OLDEST`,
  `tryEmit`): a rolled-back mint, a fold into a standing under a minute old and an unflagged first start emit nothing,
  and neither do FSR §7's classical resets. The cause reads, in order: the state loss owed before the seal; a
  `DeclareLoss` in the seal's own effects (its Tick's 48 h retry); the declaration owed before the seal; the reset's own
  cause from `mintDeclaration` (`declaredHint`: an entry at a reset carries no §7 cause in its record); the upgrade
  replacing our classical declaration (`SendRules.upgradeReplacesDeclaration`, read before the seal). `at` is the
  seal's `now` (this phone's clock), never the stamp, which may lead by θ. A loss nothing names logs and reads as
  `REQUESTED`. An outer transaction a caller opened around `locked()` can still roll back after the event (as for
  view moves). Regression: `RatchetSessionsSetTest`'s `…Emits…` cases.
- **When touching the thread's "reset the session" lines (`InboundPipeline.sessionResetNotices`, `noteDeclaredLosses`,
  `noteSessionReset`, `KIND_SESSION_RESET`, `SessionResetRecord`, `StatusNotices.sessionReset`):** a diagnostic, written
  by debug builds only (`di/MeshModule` passes `BuildConfig.DEBUG`; the default is off, so a rig's rows are its own) and
  drawn by any build that finds a row. One line per declared loss of the session set, ours from `declaredLosses` and the
  peer's from `SessionEffect.LossHeard`; none for FSR §7's resets, a blocked peer or a thread with no message. Keyed by
  the declared session and written once, at **this phone's clock**, unlike every other status notice. `MeshManager.start`
  subscribes before anything else it launches, since the flow replays nothing and the start's own step mints a restore's
  declaration. A failed write is logged and never stops the re-seal behind it. Nothing bounds how many lines one peer's
  flagged inits can write in its own thread: accepted for a debug build, and owed a bound before a release writes them.
- **When touching option (d)'s answered-init record (`AnsweredInit`, `IdentityKeyStore.answeredInits` /
  `recordAnsweredInits` / `forgetAnswered` / `forgetAnsweredWhere` / `boundAnswered`, `AnsweredInitWriter`,
  `RatchetSessions`' `onAnswered`, `SessionSetRestoredEntity.answered`, `SessionSetStore.restoredAnswered`,
  `MeshManager.markRestoreIfPending` / `markLostKeyIfPending`, `DatabaseLossMark`, `LostDatabaseKey`,
  `RatchetSessions.markAnsweredBeforeLoss`, `SessionSetStore.markAnswered` / `lostKeyMark`,
  `SessionSetRestoredEntity.lostKey`, `MeshController.forgetDeclinedRequest`, `BackupWriter`'s `beforeSnapshot`):** READ
  ADR 2026-12.p57z and the session-set contract's §3 (d), §8, §10 and §13 (revisions 37, 46, 48, 53, 176, 183 and
  184), and
  `docs/BACKUP_FORMAT.md`'s `identity.key` row. Every init of the peer's, of either kind, that this phone answered in
  the set (added a session from, or entered on) is recorded after its transaction commits, never under the lock, and
  never for a peer in `blockedNodeIds` (`AnsweredInitWriter`'s `blocked`: an init opens ahead of `InboundPipeline`'s
  `blockedNodeIds` read); the writes into `identity.key` coalesce, one
  rewrite per 30 s at most, flushed at the mesh's stop and before a backup's snapshot, since any peer whose v4 init
  opens enters the set (revision 46). The record is bounded (8 per peer, 256 in all, 48 h by this phone's clock), and a
  stamp ahead of the clock is kept until the clock passes it by 48 h (§8, revisions 63 and 65). For the caps, an entry
  stamped ahead ranks as if stamped now, and of two that rank alike the one written last is kept (§8, revision 184:
  `IdentityKeyStore.boundAnswered`, the record kept in write order). `BlockListWatch`, a contact's removal, a declined request (a DM request's Delete,
  an add-back request's Dismiss) and a request thread the retention sweep drops whole forget the peer's entries: the
  pending ones at once, the stored ones on the writer's IO scope, never the caller's thread (a tap on Main would wait on
  a Keystore seal). The writer's flush and forget share one monitor, the batch taken inside it, so a forget racing a
  flush never lets the flush write the peer back. A restore writes its state-loss marks and the restored record, for
  wiped peers only, at start before the transport, and drops the other peers' entries from the file (revision 53); a
  mark write that fails there is redone at the restore's finish, and one that fails again keeps the restore pending.
  A lost database key writes its marks the same way, at start before the restore's, with a state loss of its own kind
  (`lostKey`) that never replaces a restore's (revisions 176 and 183; the revision entry above).
  At entry the aliases join the dropped list as `ANSWERED`, with or without a state loss, and a re-served one whose
  frame passes its AEAD enters its peer (revision 48, read literally). An entry the record misses costs §13's known
  edge (a pre-wipe init added again), never a message. Regression: `IdentityKeyStoreAnsweredTest`,
  `AnsweredInitWriterTest`, `RatchetSessionsSetTest`, `BackupWriterKeystoreTest`, `MessageRequestsViewModelTest`'s
  decline, `MeshManagerTest`'s restore-mark and `aLostDatabaseKey…` cases, `LostDatabaseKeyTest`.
- **When touching `RatchetEngine.open`'s ladder (`Ladder`, `RootCandidate`), `RecvEpoch` / `SkippedKey`, the keys of
  `ratchet_recv_epochs` / `ratchet_skipped_keys`, or `RatchetCrypto.rootTag`:** READ ADR 2026-10.gcrd. A receive
  chain and a skipped key carry the tag of the root that derived it, and each root candidate reads only its own: a
  reset restarts the resetter's numbering, and an old-era frame drained under `prevRoot` after the replacement's
  purge used to plant a chain the new era's frames of that number were judged against (#135). When nothing opens,
  DUPLICATE outranks the rest but never stops the ladder early, save `RESET_FLOORED`, which outranks it (ADR
  2026-11.sfms: a flagged init is never read, so its frame's index proves nothing); a purging resolution still reads
  nothing stored.
  Regression: `RatchetEngineTest`'s #135 cases, `RatchetSessionsResetTest`, `RatchetSoakTest`'s reset,
  `SessionLabTest.oldEraDmsReadAfterTheReset…`.
- **When touching `RatchetSessions.sealResetDm`, `InboundPipeline.sendSessionReset` / `maybeRequestReset`,
  `MeshManager.seedSendFloorOpen`, `RatchetSessions.replacedAt`, or anything else that sends a DM session reset:** READ
  ADR 2026-09.qerd (with its 2026-11-01 amendment, draft) and `docs/FORWARD_SECRECY_RATCHET.md` §7. A reset the peer
  would refuse — a second root inside its one-minute floor — is never sealed: over our own unanswered init it *marks*
  that init (the reset ctl under it, v2, flagged) or declines, on the heuristic's word over an init answered under a
  minute ago it declines, and inside a minute of an answer to an init the peer took as a *replacement* (`replacedAt`:
  a reset or a marker, a rule-C reclaim, a race we won) it declines every cause but `AFTER_WIPE`, last, so the
  vectors' wording for the heuristic's decline holds. A first contact the peer established stamps nothing.
  The group seed floor counts only sends under the pairwise root held now, never `force`. Regression:
  `RatchetSessionsResetTest`, and `RestoreLabTest` under `scripts/lab-chaos.sh`.
- **When touching `FlooredResets`, `InboundPipeline.holdFlooredReset` / `dueFlooredResets`,
  `MeshManager.reopenFlooredResets`, `RatchetSessions.rootGeneration` / `resetFloorOpen`, `OpenOutcome.Failed.RESET_FLOORED`
  or `DropReason.RATCHET_RESET_FLOORED`:** READ ADR 2026-11.sfms (draft) and FSR §7. A peer reset our floor refused for
  an era we never held is held whole (signed frames only), one per peer, the newest `sentAt` winning, and dropped on
  any root change since the open (`rootGeneration`, read before the peek); the 60 s tick re-delivers it through
  `onDeliver` (`relay = false`) once `resetFloorOpen` says so on the open path's wall clock, never `clock()`, and after
  an adoption anchored on its ephemeral replays the resetter's rowless custodied DMs whose header carries that init,
  oldest first, through the one replay every adoption takes (`MeshManager.replayAnchoredInit`, the relay-reroot entry
  below). In memory: a restart loses it with the floor. Regression: `RatchetEngineTest`'s #251 cases,
  `InboundPipelineTest`'s floored-reset cases, `ResetOverRelayLabTest.aResetBobsFloorRefusedIsReOpenedWhenTheFloorEndsAndItsDmLands`.
- **When touching `OpenableLater` or `InboundPipeline.mayOpenLater`, or adding a failed-open path:** READ ADR 062 and ADR
  2026-11.p76f. The spool persists a §9.6 accounted id only for a copy the router admitted and `mayOpenLater` then calls
  settled, and a 24–48 h band
  frame custody refused has no other way back than that re-pull after a restart. Noted: group `NO_KEY` / `AEAD_FAIL`, a
  signed `RESET_FLOORED` and any signed DM failure `FlooredResets.explains`, a signed DM whose unflagged init our
  incidental floor alone refused (`InboundPipeline.unflaggedInitFloored`, the relay-reroot entry below; its `AEAD_FAIL`,
  or the `DUPLICATE` a restarted numbering meets), a seed `PendingGroupKeys` parked; never another duplicate, a bad header,
  a stale re-root, an unexplained DM failure (its cure is the sender's re-seal, a new blob) or an unsigned frame.
  Cleared by that sender's commit or held row (`settleOpened`, the group commit). Keyed by id; a copy the router dedups
  is never persisted whatever this says, since its id is anyone's to claim; in memory, 512 ids oldest first, no side effect on read. Every doubt leans true: a stale
  true costs one re-pull. Regression: `OpenableLaterTest`, `InboundPipelineTest`'s `mayOpenLater` cases.
- **When touching the stamp a seal toward a set peer goes out on — `StampSource` / `StampMark`, `RatchetSessions.SealAad`,
  the `sentAt` of `TaggedSeal` / `AnswerSeal.Sealed` / `ResetSeal.Sealed`, `SetSealer.Request.stamp`, the
  `ratchet_set_peers` columns `stampLast` / `stampLastClock` (`SessionSetStore.stampMark` / `storeStampMark`), the facade's
  `stampClock` (the wall clock by default, the lab node's in the lab), or `MeshManager.stampOwnReaction`:** READ the session-set contract §8 and §13 (revision 147, "One stamp per
  seal", and revision 148). One source per set peer, drawn under the facade's `locked {}` inside `sealSetUnderLock` from a
  clock it reads itself, never a caller's `now`: the clock as read on a step back (`StampSource.isStepBack`: the clock below
  the last draw's reading and the last stamp more than θ = 10 s ahead of it), else `max(clock, last + 1)`. A mark without
  its clock reading reads it as the last stamp; peer stamps never feed it. The mark persists on the
  peer's set row in the seal's own unit, so it moves only on commit, survives a restart and goes with the set (a wipe, a
  removal). Callers build the AAD from the draw (`SealAad`) and take the returned `sentAt` for the envelope, the row's
  `sentAt` / `frameSentAt` on a first send, a minted init's `at`, and the compact LoRa copy; a classical seal (FSR §7) keeps
  `SealAad.classical`, byte for byte. Verbatim re-serves keep their bytes and stamp; every re-seal draws afresh. A held
  reaction's flush seals the reactor's current state, and a reaction's seal stamps our own row's `updatedAt` with the draw
  in the same unit (`writeTx`), so its echo ties. Regression: `StampSourceTest`, `ResendStampTest`, `RatchetSessionsSetTest`'s
  one-millisecond and delayed-seal cases, `SessionSetRepositoryTest`'s mark case, `KnitDatabaseMigrationTest`'s 42→43
  case, `MeshManagerTest`'s held-reaction and waited-DM cases, `SessionSetNamedSchedules`' revision 147 schedules.
- **When touching a re-send's stamp or the session set's re-seal runs — `ResendStamp`, `MessageContent.ot` /
  `MessageContentV2` label 23, `MeshManager.resealAndFlood` / `resealSetDmsTo` / `releaseResealBatches` / `stillOwedAtStart`,
  `ResealRuns` / `SecondPasses`, `RatchetSessions.sealsInSet`, `InboundPipeline.writtenAt` / `deletedCopy` / `heldOrDeleted`,
  `messages.frameSentAt` (`MessageDao.raiseFrameSentAt`, `PullThroughGate`), or the deleted record (`deleted_dms`,
  `DeletedDmEntity`, `MessageRepository.isDeleted` / `forgetDeletedFrom` / `DELETED_KEPT_PER_PEER`):** READ the session-set
  contract §4, §6, §8 and §13 (revisions 68, 69, 70, 71, 75, 80, 81, 85 and 147) and `docs/WIRE_COMPAT.md`'s written-time
  precedent. Toward a peer in the set every seal takes its `sentAt`, in the AAD and the envelope, from the peer's stamp source
  (the entry below); `ResendStamp` decides only `ot`. A first send's row takes the draw as its `sentAt` and `frameSentAt`
  and carries no `ot`; every re-send, and the first flight of a DM that waited, carries the written time in `ot`. A
  classical peer's copy and a group's keep the written time, byte for byte. The receiver reads `ot`
  only off a sealed DM's plaintext, never a ctl, addressed to it in its one-to-one thread with the sender, clamped to at most
  the frame's `sentAt` plus the skew: the row's `sentAt` and both notification stamps. Carriers, custody, the spool and the
  core read the frame's stamp (`FrameOpened.sentAt`, option (b)'s answer stamp). `messages.frameSentAt` is the latest copy's
  frame stamp (written at delivery and our send, raised by our re-send and by a fresh seal of a held row); pull-through's
  `until` reads it alone. A set re-seal is a run: the newest 50 unacked not yet sealed in it, the next batch at the first
  60 s pass after a ✓✓ for any DM of the last (a delete releases nothing), a new run replacing one going, in memory; each
  batch its own dmgw second pass, never replaced, keeping ids whose latest copy is within custody's DM TTL plus the skew
  (or which didn't seal); that filter is a set pass's only, a classical pass keeping FSR §7's. A batch's own ids whose seal
  failed are retried at every pass with no ✓✓ (revision 90). A ✓✓ releases the next batch when the database ticks a DM of
  the last one or when a sealed ✓✓ for one was noted in memory (`ResealRuns.noteTick`, `InboundPipeline`'s
  `onSealedTick`), so deleting the ✓✓'d DMs never stalls a run (D8). A set re-seal is held for the spool plane under the
  session it was sealed under (`Resealed.sessionTag`, the seal's own root tag, and that session's scope). A classical
  reset's single pass replaces the peer's earlier one, as before. The start re-seal has
  no 48 h gate toward a set peer. The deleted record keeps the user's deletes of a set peer's DMs to us (one, or a whole
  thread; `recordsDeletesOf`, revisions 82 and 85: written and read for set peers only), by (sender, id) and the delete's time only, never when a message was written, at
  least 1,000 a peer oldest deleted first, never retention's trims; a contact removal drops it, `BlockListWatch`
  doesn't drop it, a backup carries it (`BackupTables.CARRIED`); a set peer's later copy of a deleted id files nothing and draws its
  ✓✓ through the sealed-again path. §13's known edge (revision 85): a DM deleted while its sender was classical can file once
  more after the sender enters the set and sends it again. Regression: `ResendStampTest`, `ResealRunsTest`, `MessageContentTest` /
  `MessageContentV2Test`'s `ot` cases, `GoldenVectorTest`, `MeshManagerTest`'s run cases, `InboundPipelineTest`'s
  written-time and deleted-record cases, `DeletedDmRecordTest`, `KnitDatabaseMigrationTest`'s 47 → 48 frame-stamp case,
  `ResealOverRelayLabTest.aSetPairsDmUnackedPastTheRelaysWindowArrivesOnItsReSealAtItsWrittenTime`,
  `PqSessionLabTest.aPeersInitStartedBeforeItHeardOurDeclarationStaysReceiveOnlyAfterASealedAgainCopyConfirms`.
- **When touching `blocked_frames` (`BlockedFrameEntity`, `BlockedFrame`), `MessageRepository.recordBlocked` /
  `heldByBlockRecord` / `isBlockRecorded` / `BLOCKED_KEPT_PER_ENTRY` / `BLOCKED_KEPT_TOTAL`, `mesh/BlockedFrames`
  (`recordAtGate`, `recordBeforeUnblock`), `InboundPipeline.heldByBlockRecord` / `heldStep` / `opensAsCtl` / `rowRefusal`,
  `HeldFrame.blocked`, `SettingsStore.unblock`'s `beforeUnblock` / `blockedSince` (`BlockStarts`), or
  `DropReason.BLOCK_RECORDED`:** READ ADR 2026-09.bts9's 2026-12-18 amendment (draft) and the session-set contract §4
  (revision 180). What a block hides stays hidden. Fails closed (`MessageRepository.writePendingBlocked`;
  `SettingsStore.unblock` answers false when `beforeUnblock` throws). `blocked_frames` keeps `BLOCKED_KEPT_PER_ENTRY`
  (2,048) per bucket and `BLOCKED_KEPT_TOTAL` (16,384) in all, is carried in a backup (`BackupTables.CARRIED`) and kept
  through a contact removal; `blocked_since` stays off a backup (`SettingsKeys.TRANSIENT_PREFIXES`). Read on the delivery
  path only, never by custody (ADR 2026-09.bts9); `InboundPipeline.heldStep`, and an unsigned frame takes ADR 059's
  door.
  Regression: `BlockHidesLabTest`, `BlockedFrameRecordTest`, `BlockedFramesLoadTest`, `InboundPipelineTest`'s
  `blocked_frames` cases, `SettingsStoreTest`'s `beforeUnblock` and `blockedSince` cases, `KnitDatabaseMigrationTest`'s
  47 → 48 `blocked_frames` case.
- **When touching the quota hold on re-sent copies — `ResendQuota` (`admit`, `hold`, `fitting`, `recordCopy`, `tag`,
  `LIMIT`, `Wait` / `WaitKind`), `resent_copies` (`ResentCopyEntity`, `MessageDao.recordResentCopy` / `resentCopiesIn` /
  `pruneResentCopies`, `MessageRepository.liveResentCopies`), `resend_waits` (`ResendWaitEntity`,
  `MessageRepository.resendWaits` / `addResendWait` / `forgetResendWaitsOf`), `MeshManager.sealOwedBatch` /
  `sealHeldBatches` / `sealStartChunks` / `sealStoredBatch` / `sealRetryWait` / `resealStartIds`:** READ the session-set
  contract §6, "How a re-seal runs" and §13 (revisions 86 to 95). A batch
  of re-sends toward a set peer, a run's first, every later one and the start pass's (batches of 50), goes only while the
  union of this phone's live re-sent copies toward every set peer and the batch's ids stays within 100, half a carrier's
  per-sender quota (`ForwardRepository.DEFAULT_MAX_PER_SENDER`). Live: stamped within custody's DM TTL plus the skew
  before now and no more than the skew after it. A batch adding no new id goes at once only while no batch is held and
  able to go; held batches go first held, first admitted, across peers. The head is the first wait able to go now
  (revision 92, `RatchetSessions.resendReadiness`): its peer seals in the set, isn't in `blockedNodeIds`, is in the keep set where
  pinned, and §5 wouldn't `Wait`; one that would keeps its place and is passed over (`ResendQuota.markStalled`), one whose
  ids all went another way is released. A second pass seals only ids already live, or new ones that fit while
  none is held; the rest are retried at later passes. Every re-sent DM copy toward a set peer counts, a late first send
  (never held) included; a ✓✓ or a re-answer counts nothing. The ledger is `resent_copies`, one row per copy by an unkeyed
  tag (SHA-256 of our node id and the DM id), no peer: it outlives a delete, a trim and a contact removal, is pruned on the
  10-min sweep and every read, is never in a backup (`BackupTables.DEVICE_LOCAL`) and goes with the database at a sign-out or
  wipe. The waits are durable (revision 91): `resend_waits` (seq, peerId, kind, ids, heldAt), one per peer and kind (a run's
  batch, a start chunk, second-pass ids that didn't fit), in first-held order; every pass visits every wait, due peer or
  not, until it goes, or its peer leaves the set, enters `blockedNodeIds` or falls outside the keep set (a contact removal drops them
  too); the end of the peer's run never drops them (revision 92). A start chunk or second-pass ids keep their place while
  any id is left; only a run's batch is released whole when admitted. A restart reads the queue back. Device-local like `resent_copies`. Start-pass ids quota holds keep their marks until the pass ends. §13's edges: a clock step forward ages the count
  early, a step back of more than 5 min drops copies from it for the length of the step, a restore or reinstall empties
  it (the count is device-local; revision 93, the clock-step edge's size), and ✓✓ mints stay outside the hold (revision
  89). Every first seal off a run's own batch, a retry's, a start chunk's or a held wait's, joins its own second pass 11
  min later, gated like any set pass (revision 94); a retry's ids leave any pass pending from the batch whose seal failed
  (`SecondPasses.forgetIds`). A user's delete edits the waits through the hold (`MessageRepository.resendWaitsDropped`,
  `ResendQuota.forgetIds`), so the cached queue and `resend_waits` never part. The set's second passes are durable too
  (revision 95): `resend_passes` (seq, peerId, dueAt, ids, unsealed), device-local, put back once per process
  (`MeshManager.restorePasses`) and sent at the first pass after they fall due; they end as a wait does (went, the peer
  GONE or in `blockedNodeIds`, the contact removed, the ids deleted through `MeshManager.onDmsDeleted`). A standing that can't be read
  (no set store, a failed read) reads as in the set: `resendReadiness` is WAITS, and a classical reset whose
  `sealsInSet` read fails takes the set's route, as a run marked `fellBack` (`ResealRuns.start`): whichever pass then reads
  the peer out of the set ends that run with FSR §7's classical re-seal, once (`endGonePeer`), unless the peer is in `blockedNodeIds`.
  Lock order: the quota hold's mutex and the passes' mutex are always taken inside a write transaction (`writeTx`, as the
  ratchet facades do), and the repository's delete hook only enqueues (`deletedDms`), so it never takes a lock inside a
  caller's transaction (a group leave); only a one-to-one thread's deletes reach it. A classical reset toward a peer whose seal goes through the set runs as the set's run
  does, under the hold. Regression: `ResendQuotaTest`, `ResentCopiesTest`, `ResealRunsTest`, `MeshManagerTest`'s quota and
  start-pass cases, `BackupTablesTest`, `KnitDatabaseMigrationTest`'s 47 → 48 case.
- **When touching what a committed reset re-seals — `MeshManager.resealRecentDmsTo`, its second pass in
  `reofferToNeighbors`, `RESEAL_WINDOW_MS` / `ResetReseal.SECOND_PASS_MS`, or `SeenSet.reopen`:** READ ADR 2026-10.dmgw
  and FSR §7. The re-seal keeps the original id, so it reaches only what it meets live past each router's 10 min
  dedup window (custody keeps the originals): it goes out once at the reset and once more 11 min later, for the ids
  still unacked, once per reset — the second pass never records an entry, and the drain is clock-driven, outside
  the link-set guards. Every copy either pass seals is also held for the link (#434, the held re-seals entry below).
  Regression: `MeshManagerTest.aResetsResealGoesOutOnceMoreAfterTheDedupWindow`, `RestoreLabTest`'s relayed-restore
  scenarios.
- **When touching the re-seals held for the link — `HeldReseals` (`look`, `hold`, `wins`, `primeSeq`, `nextSeq`, `isDue`, `backoffMs`,
  `sessionMoved`, `MAX_BACKOFF_MS`), `HeldResealsStore`, `HeldResealEntity` / `held_reseals`, `MeshManager.holdForLink` /
  `sendHeldReseals` / `heldResealsTick`, `RatchetSessions.sendableRootTags`, or `MeshMetrics.onHeldResealsSent`:** READ
  ADR 2026-10.dmgw's 2026-12-29 amendment (draft, #434) and FSR §7. Every re-seal `MeshManager.reseal` floods is held,
  one seal per (peer, DM) — by the peer's current session first (a copy whose session moved never displaces one whose
  session holds, `HeldReseals.wins`), then envelope `sentAt` and seal order (start read before the seal, `primeSeq`) —
  persisted (DB v49, device-local), and sent point to
  point to a linked peer in custody's form (`relay` true, hop spent) — at the link-up ahead of custody's digest, and on
  the 60 s tick — when never sent on a link, or a link came up since its last send at least `SeenSet.DEFAULT_TTL_MS` ago,
  or its back-off (`ResetReseal.SECOND_PASS_MS` doubling to 3 h) ran out. The flood is no attempt. It leaves on ✓✓,
  delete, 48 h past the envelope's `sentAt`, a block (any peer, read before every send), a set peer out of the set or
  keep set, or once its session can't be sent on: a set peer's live or our own pending session, never a receive-only one
  (`sendableRootTags`, not `heldRootTags`: a copy under a lost session counts toward the peer's next declared loss); a
  classical peer's current root. A copy sent at a link-up before we hear the peer's newest loss can add ids to its
  undecryptable count (custody's original may be gone, and the peer clears its list at each declaration): accepted, at
  most one extra declaration per 6 h, no loop, since hearing the loss drops those copies. Toward a classical peer the only
  guard is ADR 026's era gate, so a copy counts only while younger than the sender's clock lead; still at most one extra
  reset per 6 h, and the copies go once we adopt its reset and our root moves. Never defer the link-up send to
  a tick: a Wi-Fi Aware link can close first. Traps: never count the flood as an attempt or retry inside the dedup window; never
  remove or mark a row by id alone (by its `sealSeq`, so a newer seal written meanwhile survives); never send it
  `relay = false` (the sealed-tick form, which custody won't take). Regression: `HeldResealsTest`,
  `MeshManagerTest.aHeldResealGoesToItsLinkedPeerVerbatimWithItsHopSpentUntilTheTick`, `HeldResealLabTest`,
  `ResealCopyCountLabTest.aReSealBothPassesOfWhichMissedThePeerReachesItOnTheRadio`, `KnitDatabaseMigrationTest`'s
  48 → 49 case, `BackupTablesTest`.
- **When touching the reopen guard — `SeenSet.guardFor` / `spendTry` / `settle` / `makeRoom`, `REOPEN_GUARD_MS` /
  `REOPEN_TRIES` / `REOPEN_KEYS` / `REOPENED_MAX`, `MeshRouter.handleGuarded` / `settle` / `verifyReopened`,
  `InboundPipeline.signedBySender` / `settleReopened`, or `DropReason.REOPENED_UNVERIFIED` / `REOPENED_SPENT`:** READ ADR
  2026-10.dmgw's 2026-11-18 amendment (draft, #347). A reopened DM id stays unmarked until a copy opens or 22 min pass.
  Meanwhile the router delivers only the guarded sender's verified copies, never marks, relays or counts one as an
  overhear, gives each signature 3 deliveries a window (refilled a window after its first try, 8 signatures per id,
  LRU), and serialises one id's copies on a per-id `Mutex`. `settleReopened(id, sender)` settles only a guard naming
  that sender, and runs on a DM step's commit (decrypt path and `ratchetOnly`), the exists-gate's true answers and a row
  another sender holds — never on `DUPLICATE` (#135). The table holds 1,024 ids; full, it drops a lapsed or settled
  guard first, then the newest live guard of the sender holding the most. Traps: never mark a guarded id from the
  router, never release the guard on a signature alone (a stale genuine re-seal verifies and does not open), never drop
  a verified copy for repeating bytes that failed (ADR 2026-11.sfms's follow-up opens later), never evict guards oldest
  first, and `signedBySender` stays side-effect free (no count, key request or park). Regression: `SeenSetTest`'s guard
  and eviction cases, `MeshRouterTest`'s guarded cases,
  `RestoreLabTest.aCopyOfTheOriginalBetweenThePassesNeverCostsTheRestoredNodeTheSecondPass` and the two-custodian cases
  beside it, `ResetOverRelayLabTest.aFollowUpAheadOfItsResetOpensAfterItsSignatureHasMetTheGuardFourTimes`,
  `MaliciousForkLabTest.aFloodOfReopensFromOnePinnedIdentityNeverCostsAnotherSendersDmItsSecondPass`.
- **When touching `GroupRatchetEngine` / `GroupRatchetSessions`, `MeshManager.sealGroupRatchet` / `groupKeyPayload` /
  `currentSeeds`, the seed outbox (`group_key_sends`, `CTL_GROUP_KEY_ACK`), `InboundPipeline.flushPendingGroupKeysFor`
  / `adoptGroupSeeds` / `maybeRequestGroupKey`, `CTL_GROUP_KEY_REQ`, `MAX_ADOPTIONS_PER_DAY`, or
  `replayCustodiedGroupFrames` / `replayCustodiedSeedDms`:** READ ADR 017 and GFS §3, §4 and §7. A seed rides a v2 ctl
  DM, never v1; the outbox is the source of truth and custody only accelerates. A group frame that lands before its
  seed is custodied by its receiver and no peer will re-serve it, so adoption replays our own custody (commit
  0528b0de, and 074449d5 for a seed lost to a restart). A key request never advances an epoch; the re-distribution
  floor is 15 min per (group, member, pairwise root); a session reset forces the flush past stale acks (8a102baf).
  Eligibility is all-or-nothing per message, and a blocked member still gets seeds (ADR 010).
- **When touching `GroupRatchetStore.retireSendChains` / `sendChains` / `purgeGroup` / `purgeGroupKeepingReceive`,
  `GroupRatchetEngine.SendChain.retired` / `isRetired`, `needsNewEpoch`, the group send-chain sweep, or the rekey in `GroupRepository.recordDeparture` /
  `recordRejoin` / `leave` / `delete`:** READ ADR 2026-10.xgwj and GFS §4 rules 4 and 5, §6.1. A forced rekey, a local
  leave and a delete all retire the chain: every seed and chain key goes in the same transaction, the newest epoch's
  number stays on a key-less row, and the next mint numbers past it — the same people re-created are the same group
  id. A receiver tells two mints of one number apart by `mintedAt` alone and drops the older as stale (#167), so
  numbering only rises, except after a wipe (or a restore), which takes the seed outbox too: the outbox counts acks by
  epoch. A retired newest row is never swept — a drop after a bound was built and withdrawn, because a late or stale
  ack of the dropped number hides the restarted epochs — and drains as the previous row once a mint follows; a left
  group keeps that one key-less row. A retired row is never re-served: filter on the empty seed, never on the count
  (a rule-2 chain keeps its seed). Regression: `GroupRatchetRepositoryTest`, `GroupMembershipLabTest.aLeaveRekeysSeed…`
  / `aRecreatedGroupsSeed…`.
- **When touching a group's roster — `reconcileGroup`/`vetRoster`, `groupleave`, `GroupRepository.recordDeparture`
  / `recordRejoin`, `PendingGroupKeys`, `GroupKeyPayload.group` / `pinRosterFromSeed`, or how a member learns
  of a new group:** READ `docs/GROUP_FORWARD_SECRECY.md` §1 (the pinned founding roster) and §6.1
  (leave-rekey), then ADR 2026-09.v6fu and ADR 2026-09.mjaj. A group's id is the hash of its member set, so
  "the same people" is always the same group; membership shrinks only by your own signed leave and grows only
  by your own signed rejoin — nobody can add or remove anyone else. The seed carries the founding roster, so a
  member with no row pins the group from the seed through `reconcileGroup`'s one door (the relay-only case,
  #47); a seed without one (an older build's) is parked, never consumed. A departed member's frames, the seed
  included, are still accepted, but change neither the name nor the photo unless they rejoin them (ADR 2026-11.zpdc).
  A group request the user deleted is refused on first sight, its seeds parked unopened and its receive chains kept
  (`GroupRepository.decline`, ADR 2026-12.tv8z).
- **When touching the exists-gate's DM re-ack — `InboundPipeline.acknowledge`'s `reDelivery` / `answeredInEra` /
  `claimUnansweredDmAcks`, `InboundPipeline.sealDmReceipt`'s record, `MeshManager.flushDmAcks` / `flushHeldTicks` /
  `originateDeliveryTick`'s record, `DmReAckLedger` and its `claim`, `RatchetSessions.sealDmTagged` / `rootTagFor`:** READ ADR
  2026-10.8hn6 (draft), then ADR 018, ADR 039 §3 and §7, and ADR 2026-10.dmgw's 2026-10-29 amendment. A re-delivered DM
  to us draws a new sealed receipt only off LoRa (whose re-offer heals by re-acking), and only when the receipt we
  sealed for its id is under another session root than the one held now, has left our own custody (`ForwardStore.frame`,
  never `has`), or is older than its re-arm floor (15 min doubling to 4 h per same-era re-seal: the author custodies
  before it opens, so held is not applied). The era comes from the seal itself, under the ratchet lock, never a read
  after it; the memo records the DM's own id only, never the riding room ids. The bound holds while our receipts fit
  our own per-sender custody bucket. Both doors a re-delivery takes pass `reDelivery` (the exists-gate, and
  `loraDirectCopyTaken` for a marked signed copy), and a re-seal is an answer (`sealAnswer`, x9fa's 2026-10-29
  amendment, 8hn6's amendment): declined and held under our own unanswered reset (any reset stamp); only the
  exists-gate's unmarked re-delivery rides our own first-contact init (`rideOwnFirstContact`); a decline records nothing.
  Every signed DM ✓✓ records (#300, 8hn6's 2026-11-06 amendment): `sealDmReceipt`, and `originateDeliveryTick` for the
  coalescer's tick and a held flush, the ids sealed and never a rider or a compact tick's id. The coalescer's flush
  and a held flush ask the same rule by id, with the author's ratchet bit inside it, so a LoRa re-delivery keeps its
  compact re-ack and is bounded for the signed one. Every copy off LoRa asks, a first delivery too, on the plane and
  never on `reDelivery`. The author chooses the id, so the ledger and its claims are keyed by author and id, and the
  custody read takes only our own frame. Each seal claims the DM first (`DmReAckLedger.claim`, never a `Mutex`), reads
  the ledger second, and releases in a `finally` after it recorded or held: a record lands after the seal, and one root
  change starts two paths. A loser holds the id (`holdDeclinedTicks`, which retries past a detached set) and the claim's
  end flushes the hold (`contest`, `flushContestedTicks`), which asks the ledger, so a claim never ends a ✓✓. A set peer's first
  delivery takes the claim before its row commits (`deliverChat`) and holds it across `acknowledge` until its ledger record
  lands (`sealDmReceipt`'s `claimed`), so a seen copy opened in between (`answerExactCopy`) finds it held and draws nothing. Android-only: a port without the answer gate keeps 8hn6's
  rule as written.
  Regression: `DmReAckLedgerTest`, `InboundPipelineTest`'s re-ack cases, `DmTickOnceLabTest`,
  `MaliciousForkLabTest.aCompactDmUnderAnotherAuthorsIdLeavesThatAuthorsReceiptAlone`,
  `CustodyLabTest.aDeliveredDmBackFilledToItsRecipientPastItsSeenWindowDrawsNoSecondReceipt`.
- **When touching `CTL_RECEIPT` / `CTL_REACTION` / `CTL_PROFILE`, `AckSync.sealTick`, `MeshManager.sealDeliveryTick` /
  `sealDeliveryTickEnvelope`, `InboundPipeline.sealDmReceipt`, or the sealed profile's fan-out:** READ ADR 018, ADR
  020, ADR 033 and ADR 053, then `docs/ENCRYPTED_RECEIPTS_REACTIONS.md`. A ctl never takes the v1 wrap (a pre-ratchet
  build would persist an empty bubble): its fallback is the legacy cleartext frame. A tick is sealed once, at `owe()`,
  and re-sent verbatim on a backoff — re-sealing per retry burns chain keys and starves the receiver's skipped-key
  budget. The sealed profile carries presentation fields only, ordered by the profile version, never `pubKey` or
  `prekey`, and never inserts a peer row. Two fields ride it alone, never the cleartext frame: the badges and the
  MeshCore board's key (`meshcoreKey`, label 9, ADR 2026-11.gsqu's Stage 4 amendment; checked by `MeshcoreKey`, a
  field-only drop, never the profile's) with its bind signature (`meshcoreSig`, label 10, Stage 5d; see `MeshcoreBind`
  below); each moves a sealed-only version past the cleartext one, which `profileVersion()`
  states and every edit mints past.
- **When touching read receipts on the wire or the seal paths — `MessageContent.rm` / `MessageContentV2` label 20,
  `ReadMask`, `Protocol.CAP_READ_RECEIPTS`, `ReadSync` / `ReadRiding` / `ReadMarkStore`, `MeshManager.onMessagesRead` /
  `originateReads` / `spoolReads` / `quickReads` / `readNearby` / `inlineReadsFor` / `tellInlineReads`, `SealedTick.read` /
  `.riders`, or
  `InboundPipeline.applyReceiptIds` / `receiptReads` / `applySealedReceipt`'s `read`:** READ ADR 2026-11.z6jw, then
  `docs/ENCRYPTED_RECEIPTS_REACTIONS.md` §9. A read rides a `CTL_RECEIPT` or inline acks as a mask over the ids as
  sent; never a new ctl (the compact and unsigned doors refuse one). Toward a capable author `rm` is always present
  at a width set by the list's length alone (`ReadMask`); toward any other, absent and byte-identical. "Told" is only a `relay = true` originate or a
  `pushed` spool push, never a seal, a live-link send, a compact bit or an owed entry; a refusal is never re-sealed.
  The quick copy to a near author (`ReadSync.QUICK_DELAY_MS`, `quickReads`, the 2026-11-16 amendment) is one of those
  live-link sends: best effort, it tells nothing and moves no deadline. The same wake's spool push to a covered author
  (`quickSpool` → `spoolReads`) is the deadline's push made early, and tells only when a spool took it.
  Reads never claim or record in `DmReAckLedger` (8hn6's qualification), and the standalone frame is an answer-only
  seal that never mints an init. A due batch whose every owed read another caller holds (a batch still settling, a
  seal's riders) waits for that caller's release and keeps its deadline; it never reads as nothing owed (#336).
  Regression: `ReadMaskTest`, `ReadSyncTest`, `InboundPipelineTest`'s read cases,
  `MeshManagerTest`'s compact-mask cases, `GoldenVectorTest`, `ReadReceiptLabTest`.
- **When touching `MeshcoreBind` (`message`, `verifies`, `provenKey`, `sigBytesOrNull`), `ProfilePayload.meshcoreSig` /
  `ProfileV2` label 10, `MessageContent.normalized`'s `strictMeshcoreSig`, `MeshcoreClaimRule` / `MeshcoreBoardClaim` /
  `MeshcoreBoardReport`, `MeshcoreClaimJournal.board`, `MeshcoreClaimStore.setBoardKey` (`meshcore_board_bind`,
  `BoardKeys.MESHCORE_BIND`), `MeshcoreProfileCopy`, `MeshcoreProfilePad.MAX_PAD`, `MeshManager.meshcoreClaimForTest`, or the
  `meshcoreBindUnproven` / `sealedProfilePadMisses` counters:** READ ADR 2026-11.gsqu's Stage 5d amendment, then
  `docs/WIRE_COMPAT.md`'s bind-signature precedent and `vectors/meshcore-bind-v1.json`. The bind is the board's RFC 8032
  signature over `"knit-meshcore-bind/v1"` ‖ node id ‖ key; `MeshcoreBind.verifies` checks the key (`MeshcoreKey`) first,
  then `S < L`, then Tink, and every caller uses it. A receiver stores `meshcoreKey` only when it verifies over
  `env.senderId` (`provenKey`), never the signature; a failure drops the field alone and counts `meshcoreBindUnproven`.
  The base copy (`currentProfilePayload`) carries neither field; a direct contact's copy both or neither; every other copy
  is padded, and a pad miss is counted, never silent. Our claim needs a signature over our own node id, but the board map's
  "never our own board" reads the raw key. The store's rule makes a consent without a signature harmless for the same key
  and forgets a stale proof for a new key; `sameCopiesAs` and `spares` compare the key alone on purpose. A proof never
  breaks a contested tie. iOS mirrors the field, the strict decoder and the verify order (paired). Regression:
  `MeshcoreBindTest`, `MeshcoreBindVectorTest`, `MeshcoreClaimTest`, `MeshcoreClaimStoreTest`, `MeshcoreProfilePadTest`,
  `MessageContentV2Test`'s label-10 case, `InboundPipelineTest.aMeshcoreKeyIsStoredOnlyWithASignatureThatBindsItsSender`,
  `MeshManagerTest.theMeshcoreClaimMintsOneSealedVersionPerChangeAndNeedsTheSeam`.
- **When touching `MeshManager.broadcastSealedProfile` / `sendIntroTo`'s dedupe (`sentProfileVersions`, `SealedRecord`,
  `sealedEras`, `sealedOutsideFanOut`, `sealedFanOutLock`, `SEALED_PROFILE_STALE_MS`), `MeshcoreFanOutRule` (`spares`,
  `plan`), `OwedSeal`, `FanOutPlan` or `SealedProfileEra`:** READ ADR 2026-11.gsqu's Stage 4 and Stage 5b-1 amendments.
  An audience-only mint (a contact-set change while a MeshCore key is claimed) seals only the peers whose `keyFor` answer
  changed, those whose last copy is not known, and those whose copy was sealed 24 h or more ago or in the future (a spare
  never refreshes the seal time); every other owed session is marked sent unsealed. **A relay sees whose contact status
  changed**: the maintainer accepted that leak (2026-11-13, `SECURITY.md`); don't add cover without a new decision. A
  session is spared only when the copy it was last sealed this process is the new one's but for the version: the claim's
  own mint, the same key at both, every visible field equal, its answer equal, and no intro since. Both maps are in
  memory, so a restart seals every confirmed session once and mints nothing. The fan-out holds `sealedFanOutLock`
  (outside `profileLock`); the intro never takes it (it runs inside the inbound pipeline), marks its peer with a token
  before sealing, and a marked peer is owed and never spared until a fan-out seal clears that token; a mint the intro's
  audience read makes is fanned out by the intro. Spares and stale re-seals are counters (`MeshMetrics` seals group,
  `STATE`), never a log line. Regression: `MeshcoreClaimTest`'s fan-out cases, `MeshcoreProfileLabTest`'s contact-set,
  dark-contact and reset scenarios (their oracle uses `assertConverged`'s `sealedTo` parity mode).
- **When touching `MessageContent.styles` / `MessageContentV2` label 17, `MessageEntity.sealedContent`'s styles,
  `InboundPipeline.plaintextContent`'s styles or the normalise in `deliverChat`:** READ ADR 2026-10.p95v and
  `docs/WIRE_COMPAT.md`'s formatting precedent. A sealed message's styles come from its plaintext alone, never the
  cleartext shell; `sealedContent` is their only builder, so a re-seal carries them and a ctl never does. The value is a
  CBOR byte string forever: a wrong-typed `"s"` or label 17 fails the plaintext decode (`DECRYPT_FAILED`, nothing
  committed), malformed bytes inside it never throw. An unformatted message seals to the bytes it did before the field.
- **When touching `MessageContent.thumb` / `ChatContent.thumb` (`"th"`) / `MessageContentV2` label 21, `admittedThumb`,
  `MessageEntity.sealedContent(thumb)`, `compactCopyOf`'s thumb shed, `InboundPipeline.keepThumb` / `backFillThumb` /
  `plaintextContent`'s thumb, `MeshManager.keepOwnThumb`, or `PreviewThumbs`:** READ ADR 2026-11.sv25 (experimental, `exp/super-upscaler`) and
  `docs/WIRE_COMPAT.md`'s ThumbHash precedent. A byte string forever in all three layouts; any length decodes and
  `admittedThumb` (well formed, beside an `image/*` attachment) is the one bound, applied by both content decoders, room
  and commons delivery and the sender's own seal, never a throw. `sealedContent` takes the thumb as a required argument
  (the row holds none): the send passes ingest's, a re-seal or compact offer `PreviewThumbs.get(us, id)`, and a restart's
  re-seal goes without. A sealed message's thumb comes from its plaintext alone, never the shell. The store is keyed by
  (sender, id) and written only after the row this delivery wrote is committed as that sender's (read back), never inside
  a transaction, never for a held id (`heldId`, `heldByOtherSender`), and for a DM or group only in an accepted thread.
  The compact copy sheds the thumb before any ack, alone when that fits; the signed copy's ratchet-only open, and the
  commit race a compact copy wins, back-fill it. Regression: `MessageContentTest` / `MessageContentV2Test`'s thumb cases,
  `CompactCopyTest`, `InboundPipelineTest`'s thumb cases, `GoldenVectorTest`, `CoordinationPlaneSizeBudgetTest`,
  `LoraDirectLabTest.aPictureReplyTooLongForItsThumbOverLoraGetsItFromTheSignedCopy`,
  `MaliciousForkLabTest.aSybilsPhotoDmUnderAliceIdLeavesHerThumbAlone`.
- **When touching `MessageContent.al` / `ChatContent.al` / `MessageContentV2` label 23, `mesh/protocol/Album.kt` (`Album`,
  `AlbumTag`, `AlbumSerializer`), `admittedAlbum`, `MessageEntity.album` / `withAlbum` (`albumId`, `albumIndex`,
  `albumCount`), the `al` arm of `InboundPipeline.plaintextContent` / `deliverChat` / `RoomAttachments.admitted`, or the
  `album` parameter of `MeshController.sendChat` / `sendCommons`:** READ ADR 2026-12.tpnz and `docs/WIRE_COMPAT.md`'s album
  precedent. One message per picture, each tagged with the same five bytes (a 4-byte id, then index and `count - 1` in
  nibbles); absent on anything sent alone. Admitted only as exactly five bytes naming an index inside a count of 2–16 beside
  an image (`Album.ofWire`, `admittedAlbum`), at both content decoders, room delivery and the sender's own seal; anything
  else is dropped alone. A sealed tag is read off the plaintext only. `sealedContent` maps it from the row, so re-seals keep
  it; `compactCopyOf` never sheds it. A drawing hint: never a trust, routing, custody or download input, compared only within
  one sender's rows. Regression: `AlbumTest`, `MessageContentTest`'s album block and mapping guard, `MessageContentV2Test`,
  `GoldenVectorTest`, `InboundPipelineTest`'s album block, `MeshManagerTest.aPictureInAnAlbumSealsItsTagAndKeepsItsPlaceAndAnythingElseGoesAlone`,
  `AlbumLabTest`.
- **When touching `MessageContent.ed` / `MessageContentV2` label 22, `InboundPipeline.deliverEdit` / `planEdit` /
  `commitEdit` / `afterEdit` / `foldHeldEdit` / `editSeenHolder` / `noteEditAcked`, the `edit_seen` arm of `alreadyDelivered`,
  `MeshManager.sendEdit` / `sendEditFrame` / `editContent` / `unackedEditsToReseal` / `resealEdits`, or `DropReason.EDIT_REFUSED`
  / `EDIT_EVICTED`:** READ ADR 2026-12.awwd and `docs/WIRE_COMPAT.md`'s edit precedent. An edit is an ordinary sealed `chat`
  (ctl null) whose `replyTo` names the original and whose `ed` is the author's edit number; `ed` is read off the decrypted
  plaintext only, and `sealedContent` never sets it (`editContent` is its one builder). Each door applies it inside its own
  commit, beside its ctl arm: the DM ratchet's (`v2Commit`'s follow-ups still run, the LoRa mark is written done), the group
  chain's, one write transaction on v1, the compact LoRa door's transaction (mark written owed). The target is read off
  `replyTo`, never a row under the frame's id. Moderation runs before the commit only when a read says the edit can win; the
  guarded SQL re-checks last-writer-wins `(ed, raw sentAt, id)` inside. An edit before its original is held in `pending_edits`
  with its verdict and folded in by the persist hook that writes the original. Admitted edits are recorded in `edit_seen` per
  sender (the gate's stand-in for a row: same sender re-acked, another sender's frame takes `heldByOtherSender`) and acked
  under their own id; refused ones are counted, never recorded or acked, and never reset evidence. The author re-sends an
  unacked current edit, same id and stamp, on every DM re-seal path (reset, its second pass, the kind rule's and the re-root's
  `resealSince`), and an edit whose seal found no key stays `editSent = false` on its row, persisted, until `flushPendingFor`
  sends it on the pin of its DM peer or of a member of its group. `ed` is decoded wide (`Long`) and range-checked before any
  narrowing; a held edit's mentions are bounded (16 distinct ids, names clamped to a display name). Regression: `MessageContentTest`'s guard,
  `MessageContentV2Test.anEditTakesLabelTwentyTwoAndAMessageThatIsNotOneIsUnchanged`, `GoldenVectorTest`, `InboundPipelineTest`'s
  edit block, `EditLabTest`.
- **When touching `MessageContent.lang` / `reads` / `MessageContentV2` labels 18 / 19, `MessageEntity.sealedContent`'s
  `DeclaredLangs.of` mapping, or `InboundPipeline.plaintextContent`'s `lang` / `reads`:** READ ADR 2026-10.t2h6's
  2026-10-29 amendment and `docs/WIRE_COMPAT.md`'s declared-languages precedent. A sealed message's declaration comes
  from its plaintext alone, never the cleartext shell; `sealedContent` is its only builder and re-normalises off the row,
  so an English message by an English reader seals to its old bytes in both layouts and a ctl never carries one. Each is
  a `LanguageRegistry` index and a CBOR uint forever: a text or out-of-range value fails the plaintext decode
  (`DECRYPT_FAILED`, nothing committed), an unknown index reads as nothing. The registry is append-only, pinned by
  `vectors/wire-v1.json`'s `languageRegistry`. A label for translation and the composer's hint, never a moderation,
  trust, routing or crypto input.
- **When touching `CTL_SCOPE_CONFIG`, `MessageContent.sc` / `ScopeConfigPayload`, `InboundPipeline.applyScopeConfig`
  / `commitGroupCtl`, `ScopeConfigPolicy`, `ScopeConfigRepository`, `MeshManager.sendScopeConfig`, `RatchetSessions.sealDm`'s
  `confirmedOnly`, or the scope-config row `GroupRepository.recordDeparture` drops:** READ ADR 2026-10.m4fk (draft),
  ADR 2026-10.8kfx and `docs/SPOOL_PROTOCOL.md` §5. A config is an ordinary custodied sealed ctl, DM or group form,
  applied inside the commit that opened it; the store keeps one row per (conversation, issuer) and reads the winner
  across them, so a group member's leave drops their row alone and two arrival orders of a config and a leave end on
  the same winner. The issuer is the authenticated sender; a group config needs `sc.groupId` equal to the frame's
  group and a sender in the roster who sealed it after their last leave. The version is a clock (minutes since
  2026-01-01) and is never a reason to refuse — a refusal is final for that frame, and both the held rows and the
  clock differ between phones: every version is held, and read once this phone's clock reaches it (`eligible`). A
  refusal is the chain-advancing no-op,
  counted as `SCOPE_CONFIG_REFUSED`, never reset evidence. The sender seals only under a confirmed session — never an
  X3DH, never our own unanswered reset (#90) — and never v1 or cleartext; the compact v3 layout refuses `sc`.
  Regression: `ScopeConfigPolicyTest`, `InboundPipelineTest`'s scope-config cases, `ScopeConfigLabTest`.
- **When touching `RatchetSessions.exportedRoots` / `rootChanges`, `RatchetCrypto`'s export functions, or what the
  spool's `ScopeRegistry` reads from the ratchet:** READ ADR 019 (FSR §8, GFS §8), ADR 032 and ADR 2026-09.dcah. Only
  `pairwiseRoot` exports leave the facade, under the ratchet mutex, confirmed sessions only — a raw root never does —
  with the one exception below. A root change is an event the scope table derives on; don't fire it on an unchanged
  root.
- **When touching `IntroSync.mayAnswer` / `onAccepted` / `IntroPurpose` / `answering`, `RatchetSessions.neverSealed` /
  `exportsQuiet` / `exportPolicyChanged`, or the `contactRequest` mark on `sendIntroTo`:** READ ADR 2026-11.sc3w. An init
  is answered only when its sender isn't blocked and its DM is accepted, it shares a group we accept, or we have ever
  sealed to it on the row (never narrow it back to the DM alone: a race loser and a co-member's root-only first contact
  strand over the relay); the debt is published before the gate is read and
  every accept path calls `onAccepted`, so a racing open and accept answer exactly once. A responder we never sealed on
  (`sendEpoch == 0`, never the per-root send chain: a re-root nulls that) exports no scope for an unaccepted peer.
  Regression: `IntroSyncAnswerGateTest`, `RatchetSessionsExportTest`, `OneSidedAddLabTest`.
- **When touching `MeshManager.watchContactAcceptance` / `AcceptanceInputs` / `onAcceptanceMoved` / `ackSeedsOnGroupAccept`,
  `acceptedGroupsOf` / `newlyAcceptedGroups`, `InboundPipeline.ackGroupSeed`, or the quiet test of a tick, a seed ack, a key
  request or a seed DM:** READ ADR 2026-12.ajfq with its 2026-12-05 amendment, and ADR 2026-11.sc3w. The watcher's group
  trigger is the answer gate's group clause over the same reads (active rows, kind-0 senders unfiltered for blocking, the
  accepted, verified and authored sets), equal and never wider: a wider one spends a group's only firing on a refusal
  (#387). A group newly accepted answers each member's held init first (`IntroSync.onAccepted`). The user's own Accept
  then acks and flushes every member; any other accept only the members whose row was never sealed on, read once
  (`neverSealedMembersOf`) before the pass's own answers seal. The first snapshot
  answers but never acks. Regression: `MeshManagerTest`'s accept-hook cases, `GroupAcceptAnswerLabTest`,
  `OneSidedAddLabTest`, `CustodyLabTest`, `MaliciousForkLabTest`.
- **When touching `SeedAckLedger`, the ticket the decrypt path takes for a `CTL_GROUP_KEY`, `InboundPipeline.ackGroupSeed`'s
  `onSettled` / return, or the ack line of `MeshManager.ackSeedsOnGroupAccept`:** READ ADR 2026-12.ajfq's 2026-12-07
  amendment. The ticket is taken before the seed can pin its roster (`holdGroupKeyForUnknownGroup`) or commit, never inside
  the transaction, with no suspending lock (the pass's own ack reaches the transaction and the ratchet mutex), and settled
  on every exit (a `finally`): a leaked ticket stalls the single acceptance collector. Settled when the seal returns, before
  `originate`. The pass waits for every ticket in flight for the member, then skips only on `Sealed` at exactly the newest
  mint's epoch (never `≥`: the pipeline acks the highest adopted number); `Quiet`, `CannotSeal`, `Failed`, no record, or a
  ticket merely pending all ack. Never suppress the pipeline's own ack (lost-ack recovery), never gate the flush. Records go
  when the pass takes them and when their group leaves the active set (`retainGroups`). Regression: `SeedAckLedgerTest`,
  `MeshManagerTest`'s seed-in-flight cases, `InboundPipelineTest.eachAdoptedSeedsAckIsSettledForTheAcceptPass`,
  `CustodyLabTest.aDmSentAfterASeedAckFromACardOnlyContactShowsNoTickFromItsReceipt`.
- **When touching `RatchetEngine.SessionState.prevRootOwnInitAt`, `RatchetEngine.reclaim` / `reclaimsPrevRoot`,
  `OpenContext.sealedSinceLostRace`, `RatchetSessions.sealedSinceLostRace`, `OpenDelta.keepRecvTag` / `reclaimed`, the
  `ratchet_sessions.prevRootOwnInitAt` column, any write of `SessionState.prevRoot`, or `MeshMetrics.onRatchetReclaimed`
  (`ratchetSwappedBack`):** READ ADR 2026-10.4mjm (draft), then ADR 2026-09.pz9g's and ADR 2026-10.j67x's 2026-10-29
  amendments, ADR 026 and FSR §7. Rule C: a race loser's `prevRoot` that is its own unconfirmed init carries that init's
  own `establishedAt` (our clock); only the race-loser branch sets it, every other `prevRoot` write clears it (the
  replacement, the race win, `retirePrevRoot`, the swap, `RatchetSessions.reRoot`). A frame opening under it, on any
  rung, sealed by the peer as responder with `sentAt` more than the skew bound past the winning init's `at` (both the
  peer's clock; judged in `contextFor` so peek and commit agree), moves the loser back: confirmed initiator, its own
  `establishedAt` restored, the adopted root draining, the anchor kept, `lastResetSentAt` untouched, every receive row
  but the reclaimed root's purged. No `sentAt`, no swap (a walkie chunk). The freshness half is load-bearing: without it
  a pair whose winner restored splits. Residues: the cross-clock replacement door and a clock stepped back across a
  restore. Regression: `RatchetEngineTest`'s rule C cases, `RatchetSessionsReclaimTest`, `KnitDatabaseMigrationTest`
  27 → 28, `RestoreLabTest`'s two #189 scenarios, `LoraDirectLabTest.aLoraFirstContactLeavesNoInitInAnyTickAndSurvivesARestore`.
- **When touching `RatchetSessions.pendingResetInit` / `exports`, `ExportedRoots.pendingResetInit` / `confirmed`,
  `ScopeRoots.pendingResetInit`, `Scope.resetInit`, `ScopeFrames.mayRefill` / `ownResetInit`, the `prevRoot` slot
  `RatchetSessions.reRoot` fills over our own unanswered reset, or what `ScopeSync` pushes into a DM scope:** READ ADR 2026-10.j67x, then `docs/SPOOL_PROTOCOL.md` C-3.1-4/5 and FSR §8. Our own
  reset, unanswered, over a root it replaced (`weAreInitiator`, unconfirmed, `prevRoot` present, `lastResetSentAt ==
  establishedAt`) exports both roots while the replaced one drains, and the retiring scope takes exactly one refill:
  that reset, matched on `FLAG_RESET` and its init's ephemeral — never the session's other init-bearing frames (#90).
  A flagged reset of ours that is no longer the pending one goes into no DM scope at all (a confirmed winner would
  adopt it, a pair on two roots), and a second reset over our own keeps the drained root in the slot. While we wait,
  a peer init that derives our own `prevRoot` (`RatchetEngine.resolveSession`'s replaced-era check) on a frame that
  predates our session (`RatchetSessions.predates`, ADR 026's initiator rule) is read under it, read-only, never
  raced: the drained scope re-serves that era's init-bearing frames for 48 h. One sealed since still races. While
  the reset is unanswered the thread reads not covered (`ScopeStatus.pendingReset`, `coveredLabelsOf`). The winner
  adopting a race loser's stale flagged reset is #184. An init older than `prevRoot` still races and wins; rule C (ADR
  2026-10.4mjm) moves us back onto our reset once the peer answers it.
  Every other unconfirmed session exports nothing; a caller that wants confirmed peers reads `ExportedRoots.confirmed`
  (`broadcastSealedProfile`). Regression: `RatchetSessionsExportTest`, `ScopeSyncTest`'s carrier push,
  `ResetOverRelayLabTest.aResetToAPeerOnlyTheRelayReaches…`.
- **When touching `RatchetSessions.ownPendingResets`, `ScopeRegistry`'s `restored` seam / `RestoredDmRoots`, the
  anchor arming in `MeshManager.finishRestore`, or the reset a restore re-sends when a peer's prekey moves:** READ ADR
  2026-11.dgj2 and spool spec C-3.1-6, after the entry above. A restored phone holds no session, so its resets replace
  no root and export nothing; the anchor its backup carried (`DmScopeAnchors`, `.agents/context/storage.md`) stands in
  for the replaced root. While our own flagged reset to the peer is unanswered (`ownPendingResets`: initiator,
  unconfirmed, an init, `lastResetSentAt > 0`, whatever `prevRoot` holds) and the anchor is armed, the table carries
  the reset's root live and the anchor retiring, both taking that reset alone. A reset that supersedes the restore's
  inherits the anchor; a restore reset whose prekey is at least `IdentityKeyStore.SPK_KEEP` ids behind the peer's new
  pin is re-rooted (`restoreResetOwed`, `resetOnRestoredPeersPrekey`, settled 2 s because the drain pins older profiles
  one by one), and a pin that moved less owes nothing. Re-roots are bounded by `RatchetSessions.restoreReRoot`: one per
  `RESTORE_REROOT_FLOOR_MS` (1 h) since the last re-root (`establishedAt`, never `lastResetSentAt`, which a re-send
  also stamps), `RESTORE_REROOT_CAP` (3) per process, each
  refusal counted as `DropReason.RESTORE_RESET_REFUSED`. While unanswered, the heal basket re-sends it every 20 h as
  `RESEND_OWN` under the same init, sealed against the prekey that init recorded (`resendRestoreResets`; `REMARK_OWN`
  would decline once the pin moved), and sends nothing while a re-root is owed but held back. Each copy re-runs the
  holder's reset path and re-arms our 6 h floor. `ownPendingResets` carries the slot's previous root, which stays a
  retiring scope until it drains. None of it runs while `restorePending`.
  Regression: `RatchetSessionsExportTest`, `ScopeRegistryTest`'s restore cases, `DmScopeAnchorsTest`, `MeshManagerTest`'s
  restore-anchor cases, `RestoreOverRelayLabTest`.
- **When touching `mesh/crypto/LinkKeys` / `LinkSignals`, `MeshManager.sendLinkSignal` / `linkSignalFrame` /
  `radioSignalLane`, `LinkSignalLane`, or `InboundPipeline.handleLink` / `mayOpenLink`:** READ ADR 2026-10.a5yj, its
  2026-10-27 seal amendment and its 2026-11-26 radio-lane amendment, then `docs/DIRECT_LINKS.md` §2 and §5
  (`.agents/context/direct-links.md` routes the rest of the link). A `link` signal is a raw `LinkSignal` sealed once on
  the DM ratchet with `confirmedOnly`, after a lane says it would take it (a spool's sig, or the pair's own sealed radio
  link toward a profile with `CAP_LINK_SIG_RADIO`, L-2-8) — never by opening a session, never over our own unanswered
  reset, and no fallback. It is taken only by a lane (`LinkSignalLane`, asked by the router before the seen mark and by
  the pipeline again), from an accepted, unblocked sender over a session confirmed here, in a build that wires links; a
  failed open is never reset evidence. Lane keys come from both sides' fresh `k`, salted by the link id and bound to both ids
  in role order — never the pairwise root. Regression: `LinkKeysTest`, `LinkSignalsTest`, `InboundPipelineTest`'s link
  cases, `MeshManagerTest.aLinkSignalIsSealedOnly…`, `KeyedVectorTest`'s `linkKeys`.
- **When touching `mesh/crypto/LinkProof` / `LinkProver`, `LinkHandshake.dialPlain` / `answerPlain`, `mesh/link/LinkClaims`,
  `Protocol.CAP_LINK_PROOF` / `Protocol.hello`, the capabilities line of `InboundPipeline.storeProfileRow`, or
  `MeshManager.republishProfileIfCapabilitiesChanged`:** READ ADR 2026-11.264w (paired with knit-ios #25; the contract
  is byte-exact law). A link proof signs `"knit/link/v1/proof" ‖ role ‖ u32be(len) ‖ helloD ‖ u32be(len) ‖ helloR` over
  the HELLO bytes as received, dialer first whoever signs; verify rebuilds the bundle from the raw keys and requires its
  `NodeId` to be the HELLO's. A PROOF is never written toward a HELLO without the bit, and a bit-carrying HELLO without a
  valid nonce is a failed proof. Proof-capable means the stored profile carries the bit or a link proved the id this run;
  a peer's stored capabilities follow the presentation version, never the prekey watermark, and a build republishes its
  profile as an edit when its capabilities change, so an older frame never takes the bit back. Regression:
  `LinkProofTest`, `LinkHandshakeTest`, `LinkClaimsTest`, `KeyedVectorTest`'s link proof and `proofRejects`,
  `InboundPipelineTest`'s profile capability cases, `MeshManagerTest`'s capability republish.
- **When touching the self branch of `InboundPipeline.handleProfile` / `handleChat`, `PeerRepository.forgetSelf`,
  `RatchetSessions.forget`, or `GroupRepository.forgetSelf`:** a node never pins its own key and never holds a session
  with itself — a re-served copy of our own profile once pinned `peers[me]` and sealed every group's seed to self in a
  loop floored at 15 min (45763fb6), and the orphaned self session and seed rows outlived the fix (8333c858).
  `MeshLab.assertConverged` asserts no node holds either.
  <!-- doc-lint: allow openNewEpoch — the ADR's name for today's Ladder.openFresh -->

- **When touching `mesh/crypto/LoraDirectSeal`, the `knit/lora/v1/…` labels, `LoraDirectCrypto` / `LoraDirectInbox` /
  `LoraDirectSource`, `InboundPipeline.deliverLoraDirect` / `loraDirectCopyTaken` / `ratchetOnly`, the `lora_direct_seen`
  table (`LoraDirectSeenRepository`), `Protocol.CAP_LORA_DIRECT`, `MeshManager.offerLoraDirect` / `loraDirectSource` /
  `loraBoardMap` / `watchLoraPairs` / `bindLoraDirect`, `LORA_DIRECT_TICK_ACKS`, or `vectors/lora-direct-v1.json`:** READ
  ADR 2026-10.x9fa (its crypto half and its 2026-10-30 PKI amendment: the plaintext cap is 168 B, nine ids a tick) and
  `docs/SPOOL_PROTOCOL.md` C-3.5-5; for the board map's `loraKey` / `contact` / `contested`, ADR 2026-10.aajj (our board
  is taught a contact's key only when the profile binds it: CRC32 of the key is the node, nobody else claims it). The compact LoRa door is no `WireEnvelope`:
  a pair-sealed packet keyed by the static identity agreement under directional `knit/lora/v1/…` labels, the sender
  named by the pairTag index over pinned peers (never ourselves) and the AEAD, a `sentAt` outside 24 h back / 5 min
  forward refused at open, and no failure on it ever reset evidence. It takes a message, a `CTL_RECEIPT` or a
  `CTL_REACTION` and nothing else. A message it delivers is marked in `lora_direct_seen`, checked in `decryptAndDeliver`
  **before** the exists-gate: the signed copy then opens through the ratchet alone (peek + commit, writing only
  `ratchetDone` and shed inline acks), so no skipped key is left and an init carried only by LoRa is still processed; a
  failed ratchet-only open is `LORA_DIRECT_RATCHET_MISSED`, never `onRatchetFailure`. The signed copy's gate
  (`alreadyDelivered`, no lock) reads the row first, then the mark, then takes the exists-gate on the row it read: mark
  first, a compact commit between the reads acked a first contact's signed copy unopened (#261, x9fa's 2026-11-01
  amendment); never decide on the row alone, a mark with no row is a deleted message. A marked id is refused on the
  compact door whether or not its row exists (deleted stays deleted). Offers ride beside the signed copy only, toward a
  pinned profile with the bit, inside 23 h; the bit is ours only while the plane and its DM switch are on and a Meshtastic
  board is bound (ADR 2026-11.gsqu, Stage 4: a MeshCore door is claimed by the sealed `meshcoreKey`, never this bit; see
  `lora.md`). Regression:
  `LoraDirectSealTest`, `LoraDirectVectorTest`, `InboundPipelineTest`'s compact-door cases, `MeshManagerTest`'s compact
  cases, `LoraDirectLabTest`.
- **When touching `RatchetSessions.sealAnswer` / `sealCtl` / `AnswerSeal`, what a ✓✓ or a DM reaction is sealed with, or
  `MeshManager.HeldReactions` / `flushHeldReactions`:** READ ADR 2026-10.x9fa's 2026-10-29 amendment. A ctl that answers
  a compact-delivered DM is sealed only under a session the peer holds (ours as responder, or ours once answered),
  decided under the session lock; otherwise it is declined, nothing persisted, and the caller sends the compact copy
  alone — never a cleartext or v1 fallback (ADR 018), never a fresh init. Every re-delivery's re-ack is an answer too,
  bounded per era by ADR 2026-10.8hn6's ledger. A ✓✓ is re-drawn by the signed copy's re-ack;
  a reaction is held until the root moves; a ✓✓ sealed by any path drops its ids from the hold, and the coalescer's
  flush seals only what 8hn6's rule finds unanswered. With no session it
  declines even on an undecodable prekey. The race winner's intro answer still carries its init, and so may a
  re-delivery's re-ack riding it (#189's two doors); both are closed at the restored loser by rule C (ADR 2026-10.4mjm,
  below), not here. Regression: `RatchetSessionsSealTest`'s answer cases, `MeshManagerTest`'s
  no-session tick and reaction cases, `RestoreLabTest` under `KNIT_LAB_BOARDS=1`.

- **When touching `MessageContent.CTL_PRESENCE_KEY` / `pk`, `PresenceKeyPayload`, `PresenceKeyFrame`, `PresenceKeyPolicy`,
  `PresenceKeyEngine` / `PresenceKeyEngineStore` (its `ownKey`, `departed`, `beginSession`), `OwnPresenceKey`,
  `PresenceKeyRepository` (its `markStore`, `presenceKeysFor`, `applyHeld`), `PresenceKeyDao.setCurrentMark`,
  `MeshTransport.onOwnPresenceKey` / `onOwnPresenceKeySource` / `onTagNextRecipients` / `onPresenceKeyPassRequester`,
  `MeshManager.hearsTagNext`, `PresenceKeyPolicy.departed` /
  `hearsTagNext`, `InboundPipeline.applyPresenceKey`, `RatchetSessions.OpenedUnder` / `OpenDelta.openedRootTag`,
  `MeshManager.sealPresenceKeys` / `sealLinkReset` / `watchPresenceKeys`, the link-owed resets (`SettingsStore.linkOwedResets`,
  `finishRestore`'s split, `sendSessionReset`'s `deliver`), or `DropReason.PRESENCE_KEY_REFUSED`:** READ ADR 2026-11.xp6d
  ("The presence key", "What it costs"), then ADR 2026-09.pz9g and ADR 2026-09.qerd. Keys go only to direct contacts
  (`contacts/DirectContacts`, read fresh), only sealed under a confirmed session (`confirmedOnly`, never an X3DH) and only
  point to point over a live link to a proof-capable id: signed `relay = false`, never flooded, custodied, cast or
  relayed, padded to one plaintext size. Delivery is a reconcile of owed against sent (generations and the seal's own root
  tag, per peer, cleared when the peer's last link drops), never a queue. The engine's one lock is taken outside any
  transaction and never by the inbound arm, which runs inside the ratchet commit (Room only) and files keys by the era the
  frame opened under: only an active-root open starts a new era (`OpenedUnder.active`, the pz9g predicate), a drain orders
  against what is held and never moves a tag, an equal key is the uncounted no-op, and a refusal is never reset evidence.
  Rotation is a pure function of the rows and a fresh direct-contact read: any shrink mints fresh, never rate-limited; a
  clock-or-mark advance at most once a day of elapsed time; a mint records its generation before its row. A restore clamps a
  last generation more than a year ahead and sends the direct contacts `wipedPeers` misses their `AFTER_WIPE` reset over
  the first link, sealed once and re-sent verbatim until the session confirms — never the flood. Keys of people who stop
  being direct contacts are deleted. A direct contact's keys are listed under its id whatever another peer holds: the tag
  binds that id (xp6d's "The tag binds its owner"). Minting and sending this phone's own keys ride `BuildConfig.PRESENCE_KEYS`
  (`MeshManager.sendsPresenceKeys` → `PresenceKeyEngine`'s `sendsOwnKeys`; on in every build as shipped, independent of
  writing tags, `BLIND_ADVERT`), while receiving, storing, resolving, leavers' deletion and link-owed resets run in every
  build whatever it says.
  The advertiser's stale mark asks for a pass through `onPresenceKeyPassRequester` (once per generation, the transport's
  latch): `MeshManager` launches one `reconcile("mark")` on the session, which reads the same persisted mark; the
  15-minute heal reconcile is the backstop.
  The advertiser's own key is `PresenceKeyEngine.ownKey`, published at the end of a settle under the lock, null from
  `beginSession` (every `MeshManager.start`, before the transport) until the session's first settle, compared by
  generation and key bytes so a mark, a grow or a peer key never restarts the advertiser; never a Room read (a block
  made while stopped would air under the leaver's key); null when a settle cannot reach nothing-due; read synchronously
  through `onOwnPresenceKeySource` where a tag is about to air. `TAG_NEXT` recipients are `MeshManager.hearsTagNext`: not
  blocked (node ids, and the ids a `peers` query keyed on the blocked device tags names), not `departed` (published
  before the key), in memory, no until both are read. No mark refusal names a generation. The contacts trigger
  (`watchPresenceKeys`) combines `DirectContacts.sets` (recomputed on every input emission, never deduplicated) with
  `PresenceKeyEngine.lastRead` (a flow: the set the last completed pass of any trigger acted on, set only after it
  settled and published, null after a pass that threw) and kicks while they differ, so a pass that ended behind the
  stores or failed kicks again; the kick is conflated and a loop of its own runs it. Never `DirectContacts.observe` as a trigger: its dedup
  compares with its own last emission, so a contact added and removed while one input's query lagged (a root pass
  meanwhile put her in the key's audience) left the fresh pair waiting for a heal (#285). `observe` is for the
  level-triggered key listing alone. The mark write (`markStore`) is never inside a
  transaction, commits only after an in-transaction `PRAGMA synchronous` reads FULL, and only while its generation is
  the newest activated (xp6d's "The writer's key side"). Never a key, a tag or a root tag in a log line beside a peer
  id. Regression: `PresenceKeyPolicyTest`, `PresenceKeyEngineTest`, `PresenceKeyRepositoryTest`, `InboundPipelineTest`'s
  presence-key cases, `GoldenVectorTest`'s `messageContentPresenceKey*`, `CompositeMeshTransportTest`'s own-key case,
  `PresenceKeyLabTest`, `PresenceKeyFeedLabTest` (the key handed to the radio and the `TAG_NEXT` predicate),
  `DirectContactsObserveFoldTest` and `MeshManagerTest`'s `aRemovalTheContactsFlowNeverSawStillRunsAPassThatRotates` (the
  contacts trigger).

- **When touching the group walkie's frames — `FrameType.GROUP_CALL` (`gcall`) / `GROUP_TALK` (`gtalk`),
  `MessageContent.CTL_GROUP_TALK_KEY` / `gt` (`GroupTalkKeyPayload`, its `ph` / `PHASE_HERE` / `PHASE_LEAVE` / `c`), `mesh/crypto/GroupTalkSeal`,
  `MeshManager.sendGroupTalkKey` / `sendGroupCallLeave` / `beaconPayload` / `talkKeySeals` / `sendGroupTalk`, `InboundPipeline.handleGroupCall` /
  `beaconOf` / `beaconGroupOf` / `handleGroupTalk` / `groupWalkieFresh` / `groupWalkieWired` / `verifiesOneHop` / the `onGroupBeacon` hook,
  `MeshRouter.ONE_HOP_TYPES` / `verifyOneHop`, `GroupCallManager.FRESH_MS`, or the `GROUP_CALL_REFUSED` / `GROUP_CALL_UNOPENED` /
  `GROUP_CALL_MALFORMED` / `GROUP_TALK_UNOPENED` / `GROUP_WALKIE_STALE` / `ONE_HOP_UNVERIFIED` drops:** READ ADR 2026-11.ry36,
  `.agents/memory/roadmap.md`'s "Group mesh calls" entry and `GroupTalkSeal`'s KDoc (`docs/VOICE_CALLS.md` §3.15).
  Wired where `GROUP_WALKIE_WIRED` is (`BuildConfig.GROUP_MESH_CALLS`, every build since 2.14.0-alpha.0). A beacon is a `CTL_GROUP_TALK_KEY` sealed **once per (group, sid, kid, phase)** on
  the group sender-key ratchet under `GroupTalkSeal.beaconAad` (no frame id, no `sentAt`) and re-sent verbatim in fresh
  signed envelopes at ttl 1; a seal per beacon would mint an epoch every ~67 minutes and run receivers into
  `MAX_ADOPTIONS_PER_DAY`. The seals sit in a three-slot access-ordered cache (the live here, its leave, the next key's
  here), so a leave never evicts the here still being re-sent. A failed seal is retried no sooner than
  `TALK_KEY_RESEAL_FLOOR_MS`; a null group seal sends nothing, never v1. **The phase:** `p` is absent on a here (byte-identical
  to Phase 1) and 1 on a leave, which names the kid last beaconed and carries an **empty** `k` — never pad it to a key's
  length, since a decoder that predates `p` would read the padding as a key; so the phase shows in the ciphertext's
  length. A leave is sealed at leave time, never in advance, only while the group is held and not left, and not without
  a radio link (it is sent once). The receiver takes a beacon on its own path (never `decryptAndDeliverGroup`'s failure
  branch, a key request or a reset, #218), only from a current, accepted, unblocked member of a group it holds **whose
  thread is accepted too** (a group in message requests makes no offer), and **never commits** one: decided on the peek,
  so a phone that joins (or rejoins) after the first copy still opens a later one; any other content in a beacon commits
  and delivers nothing, and a talk key inside a `chat` is `commitGroupCtl`'s no-op. Every well-shaped beacon, here or
  leave, joined or not, goes to the call layer (`GroupCallManager.onBeacon`: an offer for a session not joined); a sid
  `FrameId.toBytesOrNull` refuses, a here whose `k` is not 32 B, a leave with any `k` and an unknown phase are
  `GROUP_CALL_MALFORMED`, never handed on and never reset evidence. A here's key is zeroed after the hook. Both types are
  dropped unread where `GROUP_WALKIE_WIRED` is off, and refused before any open when their signed `sentAt` is more than
  `GroupCallManager.FRESH_MS` (60 s) from our clock either way (`GROUP_WALKIE_STALE`): the stamp orders a member's
  beacons and sets the first stamp the replay floor counts from, so a recording is good for a minute at most. **Verify
  before relay:** the router relays before the pipeline verifies (#280), so a `ONE_HOP_TYPES` frame is relayed only when
  `verifyOneHop` (`InboundPipeline.verifiesOneHop`: signed, a pinned bundle, `NodeId` match, `MessageCrypto.verify`, no
  side effects) passes; an unverified copy is still delivered and counted `ONE_HOP_UNVERIFIED`. It stops a stranger's
  forged or unpinned junk spending the walkie bucket at every phone past an honest relay; an identity that is pinned
  (its profile flooded) still passes, and keying the bucket on the proven link (#283) is the follow-up. **The departure
  guard:** the caller's `GroupInfo` is read before `sealGroup`'s lock, so `GroupRatchetSessions.sealGroup` takes a
  `roster` read (`MeshManager.heldOthers`) that runs first **inside** its `locked()` block, in the same write transaction as
  the mint: mint and leave, delete or departure are strictly ordered (a departure's tombstone commits with its rekey, ADR
  2026-10.xgwj). A row gone or left there is `GroupSeal.Gone`: nothing minted, sealed or persisted, and
  `GroupSealing.Gone` / `ChatSealing.GroupGone` send nothing in any form — no v1 wrap, no cleartext reaction, no row saved
  into the deleted thread. Otherwise the seed goes to the caller's members less the row's `departed`, and a v1 fallback
  (ineligible member, failed distribution) wraps to that same set, never to the caller's roster. On the chat path in
  release builds too. **A rejoin inside the rejoin-rekey floor** (ADR 2026-09.v6fu) leaves our chains as they are while
  the rejoiner's own leave dropped every chain it held, so `reconcileGroup` flushes it our current seed
  (`flushGroupKeys(rejoiner, false)`, under the 15-min root-keyed seed floor; the outbox row went with the departure, so no
  force). With our chain retired by the departure and nothing minted since, there is no seed to send (root-only at most):
  the next seal mints, and that seed goes to the roster the rejoin restored. The rejoiner inside the floor can open what
  we sealed under that epoch while it was out (the floor's accepted cost). A
  chunk opens under the `SessionKey` the call layer hands for (sender, kid): its key and the joined session's id. The
  chunk is AES-256-GCM under `HKDF(k, sid, "knit/gtalk/v1/chunk")`, its nonce the frame id's
  first 12 random bytes, its AAD `header(id, sender, sentAt, sid)`, its clear `b`/`q` equal to the plaintext's; the
  call layer's replay floor (`GroupCallManager.admit`) owns replays. Both types are one relay hop by type in
  `scheduleRelay`, never custodial, fanned out, carried by a direct link or LoRa, and in `NO_KEY_REQUEST_TYPES`; cast
  through a spool only where group casts are on (ADR 2026-12.f92p, C-3.15-20): this phone's own group HERE, LEAVE and
  chunks into the group's scope, never while a re-mint is owed (`GroupRootState.remintDueAt`) or, for a HERE or a chunk,
  under a talk key minted for a roster someone has since left (`GroupCallManager.castKeySafe`), never a pairwise HERE or
  a lane invite (one off a spool is dropped before any inbox state). A group-form HERE from a build with group casts
  carries `c` (whether its sender held a cast ticket when it sealed), always written so it never changes the HERE's
  length, and never part of the seal cache's key: a ticket never reseals.
  Never a key in a log line or a `toString`. **The cast flag's plumbing:** `MeshManager`'s `groupCastsWired`
  (`GROUP_CASTS_WIRED`) sets `c` in `beaconPayload` on a HERE alone, `castTicketed()` read at seal time; `c` is **not** in
  `TalkKeySealKey` (a reseal is a chain step, toward `MAX_ADOPTIONS_PER_DAY`), so the flag holds for the kid's life; a
  LEAVE, the pairwise HERE and a build without group casts carry none. `handleGroupCall` hands `onGroupBeacon` `c == true` on a HERE (absent reads false); a LEAVE and
  every pairwise HERE hand false. `GroupCallManager` keeps it on the member's newest beacon row, sticky within one
  (session, kid) since that kid's group HERE is sealed once and its pairwise copy says false; `castUnlocked()` reads it
  for the joined session's live `inCall`. `castKeySafe()` is false while a member of the roster the own key was minted
  for has left the roster since (the rekey held back by its floor or budget): a member who left opens every cast into
  the group scope until the re-mint, so nothing under a key they held is cast. Regression: `GroupTalkSealTest` (the pins), `MessageContentTest`'s talk-key
  and phase cases (`aHeresCastFlagRoundTripsCostsTheSameEitherWayAndNothingWhenAbsent`), `GoldenVectorTest`'s
  `messageContentGroupTalkKeyHereCast` / `…CastTicketed`, `MeshManagerTest.aHereCarriesItsCastFlagOnlyWhereGroupCastsAreWiredAndATicketChangeNeverReseals`,
  `InboundPipelineTest.aGroupHeresCastFlagReachesTheCallLayerAndAbsentReadsAsFalse` / `aPairwiseHereThatSetsACastFlagHandsFalse`,
  `GroupCallManagerTest`'s cast cases, `GoldenVectorTest`'s `messageContentGroupTalkKey*` / `groupTalkChunk`, `InboundPipelineTest`'s beacon
  and chunk cases, `MeshRouterTest.aGroupWalkieFrameIsRelayedOneHopWhateverItsTtlSays` /
  `anUnverifiedGroupWalkieFrameIsDeliveredButNeverRelayed`,
  `MeshManagerTest.aMintAfterADepartureCommittedBetweenTheFindAndTheSealSkipsTheLeaver` /
  `aLeaveCommittedBetweenTheFindAndTheSealSendsNothingInAnyFormAndMintsNoChain` /
  `aV1FallbackAfterADepartureUnderTheSealWrapsToTheRosterTheSealRead`,
  `GroupRatchetRepositoryTest.aSealWhoseRosterReadFindsTheGroupGoneMintsAndPersistsNothing`,
  `InboundPipelineTest.aDepartedMemberRejoinsByItsOwnFrameAndItsEarlySeedIsReplayed`,
  `GroupMembershipLabTest.aChatSealRacingALocalLeaveFloodsNoV1FrameAndLeavesNoKeyedChain`, `GroupTalkLabTest`.

- **When touching a group call's lane invite or lane crypto — `mesh/crypto/GroupLaneSeal` / `GroupLaneCrypto` /
  `GroupLaneInbox`, `GroupLaneInvite` (Wire.kt), `MeshManager.sendLaneInvite`, `InboundPipeline.handleLaneInvite` /
  `retryHeldLaneInvite` / `openLaneInvite`, the `groupLaneKey` / `onGroupLaneInvite` hooks, `GroupCallManager.laneKey` /
  `LaneKeyLookup`, or the `GROUP_LANE_UNOPENED` / `GROUP_LANE_MALFORMED` / `GROUP_LANE_FROM_SPOOL` drops:** READ ADR 2026-12.fc65 (Proposed) and the
  group walkie entry above. Experimental, Android only. **The invite** is a `gcall` naming its group whose payload is
  `0x02 · kid · AES-GCM ct‖tag` under `HKDF(the host's talk key, salt = sid, "knit/gcall/v1/lane-invite")`, nonce the
  frame id's first 12 random bytes, AAD `MessageCrypto.header(id, sender, sentAt, sid|groupId|kid-hex)`, so it never opens
  in another group, session, frame, stamp, sender or under another kid; it costs no group-ratchet step. Every send is a
  fresh frame id and `sentAt` (never verbatim); the signed frame is returned so the lane can carry the same id. `0x02` is
  never a CBOR map, so an older build's beacon decode drops it unpeeked (`GROUP_CALL_UNOPENED` once per invite; iOS must
  drop it too). **The receiver** branches on the byte inside `handleGroupCall` only, after `beaconGroupOf` and
  `groupWalkieFresh` (never the pairwise branch, never a ratchet, so never reset evidence or a key request), drops one
  that came off a spool (`DeliveryPlane.Internet`, a cast; `GROUP_LANE_FROM_SPOOL`, ADR 2026-12.f92p) before its kid is
  read, held or tried and before the inbox records its stamp, since a phone out of radio range cannot join the group it
  names and no build casts one, and takes an
  invite only under the sender's **newest** held kid of the joined session (`GroupCallManager.laneKey`), only when that
  session's group is the frame's, only with a `sentAt` newer than the last taken from that sender in that session
  (`GroupLaneInbox`), and only when `GroupLaneInvite.validated` passes (`DIRECT-kn-` + `GroupCredentials.isValid`, the
  transfer port range, a 32-byte secret). A kid not held yet is held, one per sender, and tried once when a beacon gives
  that sender's key (within `FRESH_MS`); not joined, an older kid and a stale-by-order copy go uncounted. The handed key
  and the invite's `k` are zeroed after the hook; the passphrase is a `String` and cannot be. **The lane**
  (`GroupLaneCrypto`): per-connection direction keys `HKDF(laneSecret, hostNonce‖memberNonce, "knit/gcall/v1/lane/h2m" |
  "…/m2h")`, counter nonces and AAD the sid as `call/CallLane` (whose labels do not move), an opener that refuses
  everything after its first failure, and HELLO / WELCOME transcripts (`knit/gcall/v1/lane-hello` / `-welcome`, every
  field length-prefixed) signed by the identity key and verified against the pinned bundle whose `NodeId` is the
  expected id. Regression: `GroupLaneSealTest`, `GroupLaneCryptoTest`, `GroupLaneInboxTest`, `GroupCallLaneKeyTest`,
  `InboundPipelineTest`'s lane invite cases (`aLaneInviteOffASpoolIsDroppedBeforeItsKidIsHeldOrItsStampRecorded`), `GoldenVectorTest`'s `groupLane*`.
- **When touching `mesh/crypto/pq/` (`PqCrypto`, `KemEncapsulator`, `PqSigner`), `RatchetCrypto.x3dhInitiatePq` /
  `x3dhRespondPq` / `headerBindingBytesV4` / `messageNonceV4` / `pqspkSigningBytes` / `pqkeysSigningBytes`,
  `RatchetEngine.PqInitPayload`, or `IdentityKeyStore`'s post-quantum members (`currentPqPrekey`, `pqPrekeySeedFor`,
  `pqPublishOwed`, `recordPublishedPqKeys`, `pqSign`, `Stored.pqPrekeys` / `pqPublished`):** READ ADR 2026-11.d97g
  (its two 2026-12-04 amendments) and the pqxdh contract's §1, §3, §4 and §6 (`knit-pair/orders/pqxdh/contract.md`), which
  are byte-for-byte law with iOS. ML-KEM-1024 and ML-DSA-87 through BouncyCastle's lightweight API, never a JCE
  provider; private keys held as seeds (`d‖z`, ξ). ξ is derived from Tink's Ed25519 bytes, which are RFC 8032's seed
  (pinned), and never stored. Production signs hedged and encapsulates with a fresh `m`, each behind its seam; the
  recorded-`m` and deterministic forms live in the test sources only (`PqTestSeams.kt`), and a signature is verified,
  never compared. Verify, the encapsulation-key check and decapsulation answer false or null on a peer's bad bytes,
  never a throw. The v4 root's ikm and info are assembled only in the two `x3dh*Pq` functions; neither the KEM key nor
  `kct` enters it (contract §11), the 140-byte binding carries `kpkid` and `SHA-256(kct)`. The KEM prekey has its own id
  space and rotates with the X25519 one in the same write, newest `SPK_KEEP` kept; nothing post-quantum is minted
  while `pqOn` answers false; `Stored` is rebuilt only by `copy` (the old three-argument rebuild dropped new fields).
  Regression: `PqCryptoTest`, `BouncyCastlePqTest`, `RatchetCryptoTest`'s v4 cases, `IdentityKeyStorePqTest`.
- **When touching the post-quantum switch (`PostQuantumSwitch`, `BuildConfig.POST_QUANTUM`, `SettingsStore.debugPostQuantum`,
  `MeshManager.pqOn` / `postQuantum`), the publish (`MeshManager.publishPqKeysIfOwed`, `capabilitiesWith`'s `CAP_PQ`,
  `ProfileContent.pqv` in `currentProfileEnvelope`), the flood (`floodOwnPqKeysIfOwed`, `IdentityKeyStore.pqFloodOwed` /
  `markPqKeysFlooded`), the spool wrapper (`IdentityKeyStore.pqSpoolWrapper` /
  `recordPqSpoolWrapper`), or readiness and the want set (`PqReadiness`, `PqKeepSet`, `MeshManager.pqWants` / `pqReady` /
  `pqLocked` / `storedPqKeys` / `pqKeepSet`):** READ ADR 2026-11.d97g and the pqxdh contract's §2, §4, §5 and §7. One
  switch for every reader: on with the build default or a debug override, off while the profile withholds `CAP_PQ` or a
  ratchet bit, and on for good once this identity published or pinned (it logs one line). The build default is per
  build type (contract revision 43, the ADR's 2026-12-06 amendment): on in `debug`, off in `release` and the types that
  `initWith` it, and `scripts/release-defaults-gate.sh` fails a release build that turns it on. `CAP_PQ` and `pqv` ride the
  profile only, and only after a publish. A publish happens on the first KEM mint and each rotation (a restore's
  included), never on a timer: signed under `profileLock`, recorded in `identity.key` with a flood-owed flag, never
  custodied, then the profile republishes. The flood goes at once if a neighbour is linked, else once at the session's
  first link-up as the same frame and id; the flag survives a restart (contract §4, revision 9). Every send-side lock
  check reads `pqLocked` (`peer_pq_pins`), never the profile row's bits, which the full-row writers can race. The keep set is acceptance alone (`AcceptanceSnapshot.acceptsPeer`, not blocked), never
  `mayAnswer`. Readiness and wants are judged by the frame's raw `version` against 28 days; a `pqv` past the skew window
  wants nothing yet; a held frame past 28 days is asked for at `max(pqv, held + 1)`. Regression: `PostQuantumSwitchTest`,
  `PqReadinessTest`, `MeshManagerTest`'s `withPostQuantum…` / `aPublishThatFails…`, `IdentityKeyStorePqTest`.
- **When touching the inbound `pqkeys` path (`InboundPipeline.handlePqKeys`, `refusePqKeys`, `reopenPqKeysFor`,
  `notePqEvicted`, `PqDropped`, `PqSenderFloor`, `PqStrangerBucket`, the `PQKEYS_*` drop reasons, `PQKEYS` in `NO_KEY_REQUEST_TYPES`, `signedBySender`'s `pqkeys` shape), the
  lock in `storeProfileRow` (`lockedCapabilities`, `newestPqv`, `keepPrekey`), or `PeerPqRepository`:** READ ADR
  2026-11.d97g and the pqxdh contract's §4 and §8. The door caps `signed` at `PqKeysContent.MAX_SIGNED_BYTES` before
  decode; an unpinned sender's frame asks no key and is never parked; our own is skipped; the nine steps run in revision
  1's order, cheap ones first, so a replay never reaches an ML-DSA verify; step 4 refuses a version past the skew window
  or older than 28 days (revision 8) and ignores one at or below the frame held, or below the pin's `versionFloor`
  (which outlives a pool-evicted frame; with none held the floor's own version is that frame re-served, and re-pins:
  `PeerPqRepository.staleFor`, shared law since revision 10); a sender other than a direct contact (`PqKeepSet.direct`;
a roster-only peer too since revision 42, as one hostile contact can roster many identities) gets one newer frame an
hour (`PqSenderFloor`), and a sender outside the keep set also takes a token from the one bucket all such senders share
(`PqStrangerBucket`: 32, one back per 10 s, iOS's numbers; revision 42) — both refused as `PQKEYS_SENDER_FLOOR` before
any verify, the id noted in `PqDropped`, and a bucket refusal starts no hour; the signed
  bytes are rebuilt from the **pinned** bundle; the pin and frame land in one write that re-reads the pin. The pin cap
  evicts pins with no `peers` row first, never a kept one (pins stay untiered). The serve frames sit in three tiers
  (revision 39, `PeerPqRepository.ServeTier`, from `PqKeepSet.serveTier`): a direct contact's (`PqKeepSet.direct`, the
  DM half: accepted, verified or written to) is never evicted; a peer kept only through a group roster has its own tier
  capped at `ROSTER_MAX_BYTES` (2 MiB), oldest first; anyone else's is in the pool (`POOL_MAX_BYTES`), strangers before
  peers on a live link (`transport.neighbors`, the caller's snapshot), oldest first within each. The two caps are
  independent, and each tier scans only when its own running total passes its cap. No `PQKEYS_*` refusal is reset-triggering. The lock
  keeps `CAP_PQ` sticky for anyone and, for a pinned peer in the keep set (revision 10; read before the row's transaction
  and handed to `storeProfileRow` as `kept`), `LOCKED_BITS` (the ratchet bits and, since revision 42, `CAP_INLINE_ACK`) and the X25519 prekey pin (reversing FSR §2.1 for it): a
  pinned stranger's profile still clears them. An answer reuses its flood's id, so a `pqkeys` id dropped unread (sender unpinned, post-quantum off) is reopened
  at the router when its sender is wanted (so are the ids of clock-refused and evicted frames). `PqDropped` notes only
  frames of `pqkeys` size, keeps a sender's first four ids within the `SeenSet` window, and never evicts a live entry for
  a new sender. Regression: `PqKeysInboundTest`, `InboundPipelineTest`'s `…Pqkeys…` and
  `aLockedPeersProfile…` cases, `PeerPqRepositoryTest`.
- **When touching the v4 engine — `RatchetEngine.sealsV4` / `PeerKemPrekey` / `OpenContext.kemSecretForInit` /
  `OpenContext.heldRootsOnly` / `OpenOutcome.Failed.DOWNGRADE_REFUSED` / `OpenDelta.adoptedPqRoot` / `abandonedOwnInitAt`,
  `resolveRace`, `RatchetSessions.PqPeer` / `pqPeer` / `kemSeedFor` / `downgradeResetDue`, `DropReason.RATCHET_DOWNGRADE_REFUSED`,
  `InboundPipeline.pqShapeValid` / `refusesV1Dm`, or `MeshManager.afterPqPin` / `afterKeptByUser`:** READ ADR 2026-11.d97g (its amendment "Phase 1a and 1e as built") and the pqxdh contract's §6 to
  §10, then the session-set contract's §9 (revisions 57 and 186) for what of it is deleted. The `CTL_PQ_ROOT` re-root
  (§9) is deleted, with its at-once and next-seal triggers, its pacer, its skew wait and relay-reroot's rules 1 and 2
  (the session-set contract §9, revision 186; ADR 2026-12.p57z's 2026-12-27 amendment): ctl 14 keeps its number and is a
  no-op on receipt. A v4 frame
  is exactly one whose init carries `pq`; the seal picks it from the row under the lock, the open from the header, and the
  bad headers (v4 without `pq`, v2/v3 with it, `kct` ≠ 1,568, `kpkid` < 1, `pq` beside a carried nonce) are `BAD_HEADER`.
  One KEM secret per open, decapsulated in `contextFor` and zeroed after; a missing one nulls the prekey private, so an
  unknown `kpkid` is the missing-prekey path. **The lock is the session set's alone** (the session-set contract §1 and
  §9, revision 57): every peer whose ML-DSA key is pinned enters the set at its first signed frame carrying an init or its
  first signed v1 DM past the pin (`RatchetSessions.setPathFor`'s entry by durable evidence, below), so FSR §7's engine
  holds no lock, no kind rule (races go by the smaller id alone, the remnant guard too) and no F4 read, and the pipeline
  no owed downgrade reset, no one-off `pqkeys` want and no remnant debt: the core's lock refuses and declares (§3, §6),
  minted once this phone is ready and the peer consents. The lock's v1 half (`refusesV1Dm`) still drops a kept, pinned
  peer's v1 DM to us whatever its `sentAt`, counts it (`RATCHET_DOWNGRADE_REFUSED`, `pqDowngradeRefused` once per frame
  id, `PqRefusedFrames`, settled at once) and reopens its id; only one dated at or after the pin less
  `MAX_FUTURE_SKEW_MS` reaches the core (`RatchetSessions.enterOnV1Dm`). An unsigned copy counts only `UNSIGNED_REFUSED`.
  `DropReason.RATCHET_CLASSICAL_REFUSED` stays in `metricsJson`, always 0. **Kept for classical pairs** (§9's list,
  revision 57): F1 — a reset of any cause toward a `CAP_PQ` peer (`sealResetDm`'s `pqCapable`; the pin term went with
  revision 57) numbers past `highestLocalEpoch` and keeps receive state (its classical case is a release phone's reset
  toward a debug phone whose profile shows `CAP_PQ`, revisions 57 and 61), while a classical peer keeps ADR 027's
  restart at 1 and purge; `RatchetRepository.sweepLocalEpochs` retires nothing by the acked-past rule while a `prevRoot`
  drains (F3); a race resolved over our own pending reset re-seals the last 24 h, won or lost (`crossesOwnReRoot`,
  revision 11; `RatchetEngine.loseReSeals`, `ownPendingClassicalReset`, revisions 37 and 40; `keepReSeals`), and the race
  remnant read stays (`remnantCandidates`); §9's pending classical reset is `replacesOwnClassicalReset` (`lastResetSentAt
  > 0` and `≥ establishedAt`, a restore's marked first contact included); `resetPlan` and `remarkPlan` keep revision 37's
  order; abandoning our own classical init re-holds and flushes the ✓✓ that rode it by its root tag
  (`InboundPipeline.reAckAbandonedEra`, `DmReAckLedger.sealedUnder`, `OpenedUnder.abandonedOwnRootTag`; dropped toward a
  quiet, unaccepted peer, #377; a tick whose root moved between its seal and its record is held again,
  `reHoldIfRootMoved`); and only a proven, kept asker gets others' `pqkeys` (`KeyExchange.answerPq`, revision 12). A
  restore's reset held for readiness goes at the pin to a kept peer or a group co-member (ADR 010); any other keeps its
  hold until the user keeps the peer (`MeshManager.takeRestoreResetOwed` / `releaseRestoreReset`, `afterKeptByUser`, from
  `onAcceptanceMoved` and `BlockListWatch.onUnblocked`); the re-ask that once ended a hold (pqxdh revision 42) is deleted
  with the engine's own-reset flag that fed it (the session-set contract's revision 187: every v4 init enters the set, so none
  abandons our own reset in §7), and the hold's wait now ends only when the peer's `pqkeys` arrive and the declaration is
  minted in the set (`SetRestoreAnchorLabTest.aRestoredPhonesFirstFrameFromALockedPeerIsAClassicalInit`); a release declined for a reason that will clear (our own reset inside its floor, no usable
  prekey, a lock's declaration the group-only budget holds back, a failed send: `InboundPipeline.sendSessionResetTyped`'s
  `ResetSend.Kind`, from `RatchetSessions.DeclineKind`)
  keeps the hold, retried on the next trigger and by `pqRetryTick` from a retry-not-before backing off 60 s doubling to
  6 h (`MeshManager.sendTakenRestoreReset`, `restoreResetRetries`, `MeshManager.RestoreRetry.declineRetryAt`); the pass
  retries only a hold that declined, never a fourth trigger; a decline because a reset already went ends it (revision
  38). These are the set's own inputs (the session-set contract's revisions 186 and 187): §1's wait, §10's state-loss
  mark and the start-time rebuild. `RatchetEngine.resolveRace` reads the peer's kind for the row's bookkeeping alone; a
  race by id relies on no §7 row outside the set holding our own v4 root, since our v4 seal always enters the set
  (`RatchetSessionsSetTest.ourV4SealAlwaysEntersTheSet`). `pqDowngradeResetDeclined` and `pqGroupOnlyResetRefunded` stay
  in `metricsJson`, always 0 (revision 186's counter rule). Vector: `ratchet-v1.json` `dmV4.resetTowardPqPeerKeepsEras`.
  Regression: `RatchetEnginePqTest`, `RatchetSessionsPqTest`, `PqRefusedFramesTest`, `RatchetRepositoryTest`,
  `DmReAckLedgerTest`, `RestoreRetryTest`, `InboundPipelineTest`'s post-quantum section, `PqSessionLabTest`, `PqReRootLabTest`.
- **When touching `MeshManager.pqRetryTick`, `DropReason.RATCHET_STALE_RE_ROOT` or `MessageContent.CTL_PQ_ROOT`:** READ the
  session-set contract §9 (revision 186) and ADR 2026-12.p57z's 2026-12-27 amendment. The `CTL_PQ_ROOT` re-root and
  relay-reroot's rules 1 (the stale ctl-14 refusal) and 2 (the at-once gate) are deleted: every ctl-14 frame rode a v4
  init, which enters the set (§1), so no FSR §7 engine meets one. ctl 14 keeps its number and is a no-op on receipt
  (`InboundPipeline`'s ctl arm); `RATCHET_STALE_RE_ROOT` stays in `DropReason`, always 0, so `metricsJson`'s keys don't
  move. The 60 s pass (`pqRetryTick`) runs the held restore resets that declined; it once also ran the owed
  downgrade retries (deleted with the owed downgrade reset, the session-set contract's revision 57) and the at-once re-roots. Regression: `InboundPipelineTest`'s
  `aRetiredCtl14IsANoOpOnReceipt` and `theResetTriggeringDropsAreTheUndecryptableOnes`, `MeshManagerTest`'s restore-hold
  pass cases.
- **When touching `RatchetSessions.OpenedUnder.anchoredInitEph`, `InboundPipeline.onInitAnchored` / `replayOnAnchor`,
  `AnchorReplay`, `MeshManager.replayAnchoredInit`, `ForwardStore.liveDmChatFrames` / `ForwardDao.liveDmChatRows`,
  `RatchetSessions.opensPastReplacementFloor` / `replacementFloorEndsAt`, `InboundPipeline.unflaggedInitFloored` /
  `dueFloorWaits`, or `ScopeSync.repullOpenable`:** READ the relay-reroot contract's rule 4 (revisions 11, 13, 14, 15
  and 18) and FSR §7 ("Adopting a peer's init replays what it carried"). Every commit that newly anchors a peer init
  (an establish, a replacement, a race lost or won, a re-root, a reset, a floored reset re-opened; never a reclaim) — from
  the decrypt path, `ratchetOnly`, the walkie chunk and the beacon — replays our custody's rowless DMs from that peer to us
  carrying the init, oldest first, through `onDeliver`, once per adoption, after the init's answer; one frame's failure is
  logged and the walk goes on, and the spool's re-pull runs whatever it did: selected by sender and recipient on custody's `recipientId` index (`senderId` is not
  indexed; no schema change), the bytes of those rows alone. A replayed frame applies its whole content; it anchors and
  abandons nothing, so the delta-driven era work (`afterKindRule`, `onPeerFrameOpened`, the hook itself) does nothing for
  it, but a re-anchor of a root we had left (j67x) can apply a frame that already opened once more: one extra 24 h re-seal
  pass and seed flush at most, accepted (revision 19). A spool copy custody never held, whose own failure this pull was
  refused only by our incidental floor (a signed failure that is not curable clears the mark), is noted openable and
  accounted in memory; the adoption, the 60 s tick once that floor ends, or a root that moved while it was delivered hands
  it back once ever (`ScopeSync`'s `rePulled`), so the next connected round pulls it again, and a copy that fails again stays
  accounted. The at-once gate ignores an `establishedAt` past `now` plus the skew (a fast peer's clock, revision 19). Regression: `InboundPipelineTest`'s rule 4 cases, `ScopeSyncTest`'s re-pull case,
  `ForwardRepositoryTest`, `ReplayOnAdoptionLabTest`.

## Adding an entry

A new decision about this plane gets a bullet here — the symbols that trigger it, the ADR, and the invariant in a
sentence or two — never a bullet in `AGENTS.md`. A symbol listed nowhere is not exempt: in this plane the KDoc of
`RatchetEngine`, `RatchetSessions`, `GroupRatchetSessions`, `SessionTransactor` and `PendingGroupKeys` carries the
incident that shaped it.
