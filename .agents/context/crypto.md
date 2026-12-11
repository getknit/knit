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
  contract's §7 to §9:** READ ADR 2026-12.p57z (Proposed, not law). It proposes replacing those rules with a set of
  sessions for a pair, and lists the issues it reads as one family. The rules below stay the law until it is accepted;
  a fix that adds a repair rule says in its ADR why the proposal would not have covered it.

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
  **distinct** frame ids of `NO_SESSION`, `EPOCH_GONE` or `AEAD_FAIL` from a pinned, signature-verified sender, each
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
  oldest first. In memory: a restart loses it with the floor. Regression: `RatchetEngineTest`'s #251 cases,
  `InboundPipelineTest`'s floored-reset cases, `ResetOverRelayLabTest.aResetBobsFloorRefusedIsReOpenedWhenTheFloorEndsAndItsDmLands`.
- **When touching `OpenableLater` or `InboundPipeline.mayOpenLater`, or adding a failed-open path:** READ ADR 062 and ADR
  2026-11.p76f. The spool persists a §9.6 accounted id only for a copy the router admitted and `mayOpenLater` then calls
  settled, and a 24–48 h band
  frame custody refused has no other way back than that re-pull after a restart. Noted: group `NO_KEY` / `AEAD_FAIL`, a
  signed `RESET_FLOORED` and any signed DM failure `FlooredResets.explains`, a seed `PendingGroupKeys` parked; never a
  duplicate, a bad header, an unexplained DM failure (its cure is the sender's re-seal, a new blob) or an unsigned frame.
  Cleared by that sender's commit or held row (`settleOpened`, the group commit). Keyed by id; a copy the router dedups
  is never persisted whatever this says, since its id is anyone's to claim; in memory, 512 ids oldest first, no side effect on read. Every doubt leans true: a stale
  true costs one re-pull. Regression: `OpenableLaterTest`, `InboundPipelineTest`'s `mayOpenLater` cases.
- **When touching what a committed reset re-seals — `MeshManager.resealRecentDmsTo`, its second pass in
  `reofferToNeighbors`, `RESEAL_WINDOW_MS` / `ResetReseal.SECOND_PASS_MS`, or `SeenSet.reopen`:** READ ADR 2026-10.dmgw
  and FSR §7. The re-seal keeps the original id, so it reaches only what it meets live past each router's 10 min
  dedup window (custody keeps the originals): it goes out once at the reset and once more 11 min later, for the ids
  still unacked, once per reset — the second pass never records an entry, and the drain is clock-driven, outside
  the link-set guards. Regression: `MeshManagerTest.aResetsResealGoesOutOnceMoreAfterTheDedupWindow`,
  `RestoreLabTest`'s relayed-restore scenarios.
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
- **When touching `GroupRatchetStore.retireSendChains` / `sendChains` / `purgeGroup`, `GroupRatchetEngine.SendChain.retired`
  / `isRetired`, `needsNewEpoch`, the group send-chain sweep, or the rekey in `GroupRepository.recordDeparture` /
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
  end flushes the hold (`contest`, `flushContestedTicks`), which asks the ledger, so a claim never ends a ✓✓. Android-only: a port without the answer gate keeps 8hn6's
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
  independent, and each tier scans only when its own running total passes its cap. A full owed table
  (`PqOwedResets`) gives a roster-only debt up to a direct contact's (§8, revision 39). No `PQKEYS_*` refusal is reset-triggering. The lock
  keeps `CAP_PQ` sticky for anyone and, for a pinned peer in the keep set (revision 10; read before the row's transaction
  and handed to `storeProfileRow` as `kept`), `LOCKED_BITS` (the ratchet bits and, since revision 42, `CAP_INLINE_ACK`) and the X25519 prekey pin (reversing FSR §2.1 for it): a
  pinned stranger's profile still clears them. An answer reuses its flood's id, so a `pqkeys` id dropped unread (sender unpinned, post-quantum off) is reopened
  at the router when its sender is wanted (so are the ids of clock-refused and evicted frames). `PqDropped` notes only
  frames of `pqkeys` size, keeps a sender's first four ids within the `SeenSet` window, and never evicts a live entry for
  a new sender. Regression: `PqKeysInboundTest`, `InboundPipelineTest`'s `…Pqkeys…` and
  `aLockedPeersProfile…` cases, `PeerPqRepositoryTest`.
- **When touching the v4 engine and the lock — `RatchetEngine.sealsV4` / `PeerKemPrekey` / `OpenContext.kemSecretForInit` /
  `peerLocked` / `OpenOutcome.Failed.DOWNGRADE_REFUSED` / `OpenDelta.adoptedPqRoot` / `abandonedOwnInitAt`, the kind rule in
  `resolveRace`, `RatchetSessions.PqPeer` / `pqPeer` / `kemSeedFor` / `sealPqReRoot` / `PqReRootFrame` /
  `downgradeResetDue` / `classicalSessionPeers` / `ResetCause.PQ_ROOT`, `PqReRootPacer`, `DropReason.RATCHET_DOWNGRADE_REFUSED`,
  `InboundPipeline.pqShapeValid` / `refusesV1Dm` / `onDowngradeRefused` / `endOwed` / `askResetAgain`, `PqOneOffWants`, or
  `MeshManager.reRootAtOnce` / `afterPqPin` / `afterKeptByUser` / `endRestoreHold` / `downgradeWants`:** READ ADR 2026-11.d97g (its amendment "Phase 1a and 1e as built") and the pqxdh contract's §6 to §10. A v4 frame
  is exactly one whose init carries `pq`; the seal picks it from the row under the lock, the open from the header, and the
  bad headers (v4 without `pq`, v2/v3 with it, `kct` ≠ 1,568, `kpkid` < 1, `pq` beside a carried nonce) are `BAD_HEADER`.
  One KEM secret per open, decapsulated in `contextFor` and zeroed after; a missing one nulls the prekey private, so an
  unknown `kpkid` is the missing-prekey path. The lock binds only the keep set (revision 10: `RatchetSessions.pqKept`, read
  outside the lock; a pinned stranger is not locked, and its classical init that would replace a post-quantum root is
  `RATCHET_CLASSICAL_REFUSED`, uncounted). It refuses a classical init from a locked peer past the anchor, held
  root and staleness checks (never a remnant read), and a v1 DM to us; a refusal counts `pqDowngradeRefused` and, signed,
  live and in era, sends the v4 reset at once within the 6 h floor (`lastUnreadableResetAt`, which the re-root never
  writes), or raises one want when not ready (`PqOneOffWants`: it lives with its debt, revision 42 — raised again by each
  not-ready retry, ended when the owed entry settles, expires or is evicted, `InboundPipeline.endOwed` →
  `onDowngradeWantEnded`, or when `downgradeWants` finds nothing owed (`owesDowngradeReset`, expiry read), at the pin,
  or at readiness). The kind rule (post-quantum beats classical) runs before the ids; a race resolved over our own pending re-root or
  reset re-seals the last 24 h, won or lost (`crossesOwnReRoot`, revision 11; see below for revision 37's split); a responder re-roots only once its clock
  passes the classical root's `establishedAt` plus the skew (`pqReRootPlan`), and a re-root takes the floor rule first:
  over §9's pending classical reset (`replacesOwnClassicalReset`: `lastResetSentAt > 0` and `≥ establishedAt`, whatever
  the slot holds, a restore's marked first contact included, never only `pendingResetInit`'s replaced-root case) it is
  declined FLOORED inside the 60 s floor before `resetPlan`'s superseded-prekey rule, and past it re-roots carrying
  `CTL_SESSION_RESET` (revision 42); the next-seal re-root rides only a DM the user
  sends or `flushPendingFor`'s waiting DM, never `MeshManager.reseal`'s re-seals (`resealAndFlood`'s `reRoot`, revision
  10); `resetPlan` judges our own pending init toward a ready peer in revision 37's order, ahead of the after-wipe rule — a
  superseded `pkid` or `kpkid` re-roots at once (`prekeySuperseded`), our own pending classical reset inside the reset
  floor declines any cause, then a classical init re-roots, never marked — `remarkPlan` (`REMARK_OWN` / `RESEND_OWN`)
  follows the same order except rule 1, where a superseded prekey waits for `restoreReRoot`'s own floor and cap (dgj2,
  revision 40); a race lost over our own pending re-root, or over §9's pending classical reset (a restore's marked first
  contact included), re-seals the window whatever the previous-root slot holds (`RatchetEngine.loseReSeals`,
  `ownPendingClassicalReset`, revisions 37 and 40), a race won only while its drained root leaves the slot and no peer
  init is anchored (`keepReSeals`); and only a proven, kept asker gets others'
  `pqkeys` (`KeyExchange.answerPq`, revision 12). The stage 3 lab's findings: a reset of any cause toward a `CAP_PQ`
  or pinned peer (`sealResetDm`'s `pqCapable`, or the raw pin `pqPeer(…).locked`, never the keep-set-bound lock) numbers
  past `highestLocalEpoch` and keeps receive state as the re-root
  does — a locked peer that refused it seals on the replaced root against our old epochs — while a classical peer keeps
  ADR 027's restart at 1 and purge; `RatchetRepository.sweepLocalEpochs` retires nothing by the acked-past rule while a
  `prevRoot` drains; abandoning our own classical init re-holds and flushes the ✓✓ that rode it
  by its root tag (`InboundPipeline.reAckAbandonedEra`, `DmReAckLedger.sealedUnder`, `OpenedUnder.abandonedOwnRootTag`,
  `ResetSeal.Sealed.abandonedRootTag`; dropped toward a quiet, unaccepted peer, #377; a tick whose root moved between its seal and its record is held again, `reHoldIfRootMoved`); and each refused frame id counts once
  (`PqRefusedFrames`, per sender), however many copies the re-open lets through; an unsigned v1 copy counts only
  `UNSIGNED_REFUSED`. Counted is not settled: a refusal whose reset was deferred (not ready, inside the 6 h floor, a
  reset qerd declined) stays owed per sender (`InboundPipeline.retryOwedDowngrades`) and runs its gates again, uncounted,
  from its retry-not-before — on a copy, on `MeshManager.afterPqPin` (forced, whichever id is smaller) or on the 60 s
  re-root tick — taking the group-only budget only on a run about to seal (refunded in a `finally` when nothing sealed).
  Every retry reads the lock again and settles a frame from a peer no longer locked (blocked, out of every group, its
  request ended; `onBlocked` also clears it, #329's shape); a decline backs off from 60 s doubling to the 6 h floor; an
  owed reset expires a day after the refusal of the newest frame it carries, newest by signed time (a retry or an older
  frame replayed keeps the anchor; declines carry over); a reset that seals settles every frame of the sender's
  (`PqRefusedFrames.settleAll`); `PqOwedResets` evicts group-only senders before contacts; and `afterPqPin` retries
  before a restore's reset, which then declines. A restore's reset held for readiness goes at the pin to a kept peer or a
  group co-member (blocked or not, ADR 010); any other keeps its hold until an accept or an unblock releases it
  (`MeshManager.takeRestoreResetOwed` / `releaseRestoreReset`); at a DM accept or verify (`onAcceptanceMoved`'s newly
added) and an unblock (`BlockListWatch.onUnblocked`) the owed retry toward that peer runs forced whether or not a hold
exists, then the release without a second forced run (`MeshManager.afterKeptByUser`, revision 42: a roster-only debt
deferred on the shared budget goes once the user accepts its sender); a hold ends when our reset's ask is sealed again
under an adopted root (`InboundPipeline.askResetAgain` → `onResetAskedAgain` → `MeshManager.endRestoreHold`, revision
42), and one whose ask fails to seal is kept; a release declined for a reason that will clear (our own
  reset inside its floor, no usable prekey, a failed send: `InboundPipeline.sendSessionResetTyped`'s `ResetSend.Kind`, from
  `RatchetSessions.DeclineKind`) keeps the hold, retried on the next trigger and by `pqReRootTick` after the owed retries
  from a retry-not-before backing off 60 s doubling to 6 h (`MeshManager.sendTakenRestoreReset`, `restoreResetRetries`);
  the pass retries only a hold that declined, never a fourth trigger; a decline because a reset already went ends it
  (revision 38), which also retries the owed reset first, forced, as the
  pin does: an accept pass landing after the pin would otherwise send the restore's marker ahead of the pin's retry and
  floor the owed v4 reset 6 h. F4 (revisions 22, 25–33): a locked peer's unflagged
  classical follow-up is read read-only at all three refusal sites (`RatchetEngine.lockedRemnantCandidates`,
  `isLockedFollowUp`; the race remnant stays for any peer), its own chain under its own tag, never adopted or counted,
  reported as `OpenDelta.remnantInit` (`OpenedUnder.remnantInitClassical`); a locked side with a confirmed post-quantum
  session that reads a signed classical remnant newer than it (`init.at` against `establishedAt` on its own clock, Q4:
  `InboundPipeline.remnantPostdates`) makes its own v4 `UNREADABLE` reset owed through the uncounted owed-downgrade path
  (`InboundPipeline.oweResetOnRemnant`, `PqRemnantResets`: once per ephemeral, once per peer per 6 h, in memory). Revision
  28 replaced revision 22's `CTL_SESSION_RESET` ask under the v4 root, which a wiped peer can't open and a heuristic
  reset only answers with more classical re-seals. `InboundPipeline.meetsOwnInit` settles a refusal only while our own
  post-quantum init is unconfirmed (revision 30); a confirmed root we initiated goes through `isLiveEvidence`, so a wiped
  peer's flagged classical reset with no follow-up still gets our v4 reset. The remnant's run swaps `isLiveEvidence` for
  Q4 on the remnant's raw init stamp (revision 31: revision 30's clamp before the comparison darkened a responder whose
  peer runs ahead), stored in the owed entry clamped to `max(now, establishedAt) + MAX_FUTURE_SKEW_MS` (`PqOwedResets.Entry.stamp`) and
  re-checked with the lock on every retry (revision 29); every gated remnant's refresh raises that stamp to the larger of
  the stored one and its own, each clamped at its own read, never lowering it (`PqOwedResets.refresh`, revision 37), so a
  root established between two remnants' stamps keeps the debt. The entry settles by that clock rule alone, with no root tag (revision 33,
  withdrawing revision 32's: a root moved to the peer's own older v4 reset, delivered late after its wipe, settled the
  debt and stranded our direction); the accepted cost is at most one redundant v4 reset, after another reset of ours
  while the peer's clock runs ahead or when the peer's own v4 reset lands within the skew of the stored stamp (ADR 026's
  cost). The entry expires 24 h after the newest remnant that passed the
  gate, floored or raised (`PqOwedResets.refresh`, revision 31); a re-raise keeps its declines, its first run is not
  deferred to the previous retry-not-before, and the back-off resumes after it (revision 32). It never reopens the id; past the
  group-only budget it stays owed, deferred as a decline, rather than feeding the 3-frame heuristic (revision 29); it
  takes the sender's owed entry over whatever its signed time (`PqOwedResets.owe`'s `takeOver`, revision 30: its copies
  read DUPLICATE, so the entry is its only retry); and it never moves `pqDowngradeRefused` or the declined counter.
  `PqRefusedFrames.defer` leaves a frame `settleAll` settled mid-run settled, and nothing is owed for it. F2's abandoned root tag
  is set only for an abandoned classical init of ours. Vector: `ratchet-v1.json` `dmV4.resetTowardPqPeerKeepsEras`. Regression:
  `RatchetEnginePqTest`, `RatchetSessionsPqTest`, `PqReRootPacerTest`, `PqRefusedFramesTest`, `RatchetRepositoryTest`,
  `DmReAckLedgerTest`, `InboundPipelineTest`'s post-quantum section, `PqSessionLabTest`, `PqReRootLabTest`.

## Adding an entry

A new decision about this plane gets a bullet here — the symbols that trigger it, the ADR, and the invariant in a
sentence or two — never a bullet in `AGENTS.md`. A symbol listed nowhere is not exempt: in this plane the KDoc of
`RatchetEngine`, `RatchetSessions`, `GroupRatchetSessions`, `SessionTransactor` and `PendingGroupKeys` carries the
incident that shaped it.
