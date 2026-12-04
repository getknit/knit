---
id: "2026-12.ajfq"
slug: a-tick-to-someone-who-added-us-does-not-answer-their-add
title: "A tick to someone who added us does not answer their add"
date: 2026-12-04
topics: [crypto, receipts, contacts, privacy, groups]
---

# ADR 2026-12.ajfq — A tick to someone who added us does not answer their add

Status: Accepted (2026-12-04). Paired with knit-ios (contract `quiet-ticks`, Android leads). Amends ADR 2026-11.sc3w,
ADR 018, ADR 017 (and its spec, `docs/GROUP_FORWARD_SECRECY.md`), ADR 033, ADR 053, ADR 2026-09.aa27, ADR 2026-09.y5f3 and ADR 2026-10.x9fa. Issue #377.

**What was observed.** ADR 2026-11.sc3w holds B's answer to A's add until B's user adds A. Some seals B's phone made
by itself, under the session A's intro built, ended that hold without B's user acting (#377).

**What changed.**

- **The quiet test.** B is quiet toward P when both hold:
  - B holds a session row with P on which B is the responder and has never sealed (`neverSealed`:
    `!weAreInitiator && sendEpoch == 0`). No session at all is not quiet.
  - P isn't accepted, judged by exactly the acceptance half of the answer gate, with the same reads
    (`AcceptanceSnapshot.acceptsPeer`): one snapshot, and P's DM accepted (the accepted set with commons accepts,
    verified, or written to), or P a member of a `groups.active()` group the snapshot accepts.
  - There is no blocked clause. Blocking or unblocking P never moves a tick between sealed and clear, so a block
    never shows on the air (ADR 010). The acceptance reads don't read the block list.
- **Where it is decided.** `RatchetSessions.sealCtl(answer = false, …, acceptedPeer = …)`, inside the lock, from the
  row the seal would use. Only when that row is never-sealed does the seal leave the lock, read acceptance and come
  back once. Still quiet and unaccepted, it answers `AnswerSeal.Quiet` and persists nothing: no ratchet step, and
  `sendEpoch` stays 0. Otherwise it seals as `sealDm` would, a first contact's X3DH included. Acceptance is never read
  under the mutex, since a DataStore read can't join the transaction, and it is read only when a quiet row exists, as
  `exportsQuiet` is.
- **Ticks go in the clear.** `MeshManager.sealTick(answer = false)` passes the gate. `Quiet` counts `receiptsQuiet`
  and comes back as a tick that cannot seal, so AckSync sends the cleartext `receipt` it already sends when a tick
  can't seal on every route: a live owe, a link flush, the ride deadline, an escalation and a spool push. The receipt
  has a fresh id, is signed, `relay = false`, and goes point to point. A batch comes back as one cleartext entry per id.
  `receiptsSealedFallback` keeps counting failed seals only. Every receiving build already marks a cleartext tick for
  a room or group post delivered, so no wire byte moves.
- **The seed ack and the key request wait.** `InboundPipeline.ackGroupSeed` sends no ack while B is quiet toward the
  seed's sender (`groupSeedAcksHeld`). Adoption and the custody replay go on as before. The sender's outbox re-sends an
  unacked seed, and a re-send B already holds answers `AlreadyKnown`, so the first copy after B stops being quiet is
  acked. `maybeRequestGroupKey` sends nothing toward a quiet sender (`groupKeyRequestsHeld`) and skips
  `markKeyRequested`. `noteUndecryptable` only checks, so the next undecryptable frame may still ask.
- **The held acks go when B accepts the group.** When a group id newly enters the accepted set
  (`MeshManager.onAcceptanceMoved`), B acks, once, the newest seed it holds from each member of that group, through the
  same gate, which now passes. "Newest" is the newest mint, the greatest `(mintedAt, epoch)`, never the highest epoch
  number: a sender that wiped and re-minted from epoch 1 keeps its old era's chains draining for 48 h, and acking the
  old era's higher number would mark epochs B never adopted as acked, so they would never be re-sent. After each ack B
  runs its floored re-send pass for that member (`flushPendingGroupKeysFor`), so its own held seed and root gossip go
  now rather than at the next trigger; accepting a peer's DM runs the same pass for that peer. Nothing records which acks were held: an ack the sender already has is a stale ack there,
  idempotent and moving no floor. Nothing is persisted either, so a group accepted while the mesh was stopped waits for
  the sender's next re-send, as does one accepted by B's first write to it, which no watcher sees. Accepting a member's
  DM sends no ack: sc3w's answer confirms that session, and the ack follows the sender's next re-send.
- **Seed DMs wait too.** Every seed DM B sends by itself toward a member it is quiet toward is held
  (`groupSeedSendsHeld`): both halves of `flushPendingGroupKeysFor` (the root-only gossip, and a seed from B's own
  chain, even one a reaction minted), `redistributeGroupKey`, `gossipGroupRoot` after B adopts or mints a root,
  `onGroupRootCtl`'s correction of a lagging sender and a reset's forced flush. A held send also leaves the seed floor
  as it was. A held send writes no
  `lastRootGossipVersion` and no outbox row, so it goes once B stops being quiet. With the spool on, the common case is
  B echoing back the root it just adopted from A's own seed: adoption doesn't record a gossip, and that record lives in
  memory only, so only the gate keeps it shut.
- **Not held: the distribution a user's act starts.** A post, a reaction or a walkie key in a group can mint B's chain
  and send its seed to every member at once (`distributeGroupSeed`). That is a seal the user starts: it seals under a
  quiet row as a DM or a reaction does, and so confirms that member. Posting doesn't accept the group in time to
  matter: the post's own row, which accepts it, is stored only after the seal, and a reaction or a walkie key writes no
  row at all.
- **The sender's seed re-sends back off.** On the other side of a held ack, the sender can't tell a quiet member from a
  slow one, so every re-send of a seed a member hasn't acked doubles that member's floor in
  `MeshManager.seedSendFloorOpen`, as the cost below spells out. Without it, a few invitees who hadn't accepted a group
  would fill the sender's per-sender custody quota with seed copies and push the sender's own frames out of carriers.
- **Unchanged:** the answer gate, IntroSync, the fan-out spare, the DM ✓✓ (still sealed, and it still confirms the
  sender, sc3w's accepted cost), read receipts, resets, every seal the user starts, a tick or key request with no
  session (it still starts an X3DH), receiving, and custody.
- **Commons.** A commons poster is accepted on first sighting (`acceptFromCommons`), so on Android a commons tick is
  never quiet.

**The alternatives.**

- **Hold the tick, as a declined ✓✓ is held.** The tick would keep its sealed form, but A would show no tick from B
  for as long as B never adds A. The contract picked the clear form: a Nearby post is public, and the tick carries
  only its id.
- **Gate `AckSync.canSeal` so a quiet author's tick never parks.** That would split the decision across the lock and
  cost an acceptance read on every owe. A parked tick toward a quiet author reaches the cleartext form at its flush.
- **Make a DM's ✓✓ something other than a seal.** That is #290's DM half, out of scope here.

**What it costs.**

- **A quiet tick can be read on the air.** An on-path observer sees B tick A's post in the clear where B seals its
  ticks to others, so it learns that B holds no answered session with A. ADR 018 refused this downgrade. This ADR makes
  an exception for quiet rows only.
- **A quiet room or group tick loses its escalation and its spool route** (ADR 033, ADR 2026-09.y5f3). It reaches A
  only over a link, or by a best-effort `fastSend`, under the cleartext retry's backoff. If A and B never link, A's post
  or group message may show B's tick late or never. That includes a room tick toward a multi-hop author: it used to
  ride the escalated group tick, relayed and custodied, and that vehicle now goes point to point
  (`TopologyLabTest`'s five-node line).
- **Strangers whose session one side's tick began stay one-sided** until one of them accepts the other or writes. The
  initiator's every seal keeps carrying its init, and the initiator never resets a session that never confirms.
- **An unacked seed is re-sent, backing off**, until B accepts the sender, or the group, whose acceptance acks at once. The sender re-sends on
  link-up, the 60 s re-offer, profile re-arrival and a reset, while the member's acked epoch trails; over a relay alone,
  only on profile re-arrival. Each re-send of a seed the member hasn't acked doubles that member's floor
  (`MeshManager.seedSendFloorOpen`): 15, 30, 60, 120 and 240 minutes, then 8 hours. It drops back to 15 minutes on the
  member's ack of the stamped seed's epoch or a later one (a stale ack changes nothing), the member's committed key
  request for the group, a new epoch of the sender's chain, a new pairwise root or the member's reset. A first send of a
  new seed goes at once, and the floor lives in memory. A member that keeps sending key requests holds the sender at the
  15-minute floor, as any member already could. The sender can't tell a quiet member from a slow one, so this applies to
  every member that hasn't acked. Linked all day that is about 8 custodied copies in the first 24 h per group and quiet
  member, then 3 a day, each counting against the sender's 200-row custody quota for 24 h; without the back-off it was
  up to 96 a day. Root-only gossip doesn't back off: it goes once per root version already.
- **A group root can split.** With the spool on, a root B holds that A lacks reaches A only from another member, or once
  B accepts. Until then, if B is A's only source of the newer root, A and B hold different roots and the group's relay
  scope is split between them.
- **A held key request:** if B missed A's seed, A's group messages stay unreadable on B until B accepts the group or
  A, or A's seed re-send arrives.
- **Each tick toward a quiet author** costs one acceptance snapshot and a second pass of the lock.
- **A held send costs a little local work at each trigger.** While B is quiet toward a member, the root gossip it holds
  for that member never clears `rootDue`, so every link-up and 60 s re-offer runs the hold's check again: the seed
  floor, the lock passes and one acceptance read per flush, for as long as the row stays quiet. Nothing goes on the
  air.
- **Still open:**
  - sc3w's costs: the DM ✓✓ and B's own resets still confirm a stranger.
  - **Residual:** an ignored add can still be answered without the user after a long hold (#383).
  - **Residual:** a session this phone began before the other side's add (#382).
  - **Residual:** a member's ack of an old era's higher epoch after its sender re-minted stops the sender's re-sends
    until a key request recovers them (#384). It predates this change; the ack on accept adds a trigger.
- **The shared vector assumes a receiver that isn't quiet.** `ratchet-v1.json`'s `groupKeyAckBack` is read by
  `InboundPipelineTest`'s replay with the receiver accepting the group. The quiet path is pinned by its own tests.

Regression:

- `RatchetSessionsSealTest`: `aGatedCtlTowardAQuietPeerSealsNothingAndAsksOnlyOnANeverSealedRow`,
  `aGatedCtlWithNoSessionSealsAnInitWithoutAskingAcceptance`, `anAnswerTakesNoAcceptanceGate`.
- `AcceptsPeerTest.acceptsPeerEqualsTheAnswerGatesAcceptanceHalfOnEveryRow`: the quiet test's acceptance equals the
  answer gate's.
- `MeshManagerTest`: `aRoomTickToAQuietUnacceptedAuthorGoesAsTheCleartextReceiptAndSealsNothing`,
  `aRoomTickToAnAcceptedAuthorSeals`, `aRoomTickToACoMemberOfAnAcceptedGroupSealsAndOfARequestGroupGoesClear`,
  `aBlockNeverChangesWhetherATickSeals`, `aRoomTickUnderASessionWeStartedSeals`, and the accept hook's
  `acceptingAGroupAcksEachMembersNewestAdoptedSeedThroughTheGate`,
  `acceptingAGroupAcksAReMintedSendersNewMintNotItsDrainingHigherEpoch`, `acceptingAGroupFlushesTheSeedHeldTowardTheMember`,
  `acceptingAMembersDmFlushesTheHeldSeedAndAcksNothing`, `theFirstDmToARequesterFlushesTheHeldSeed`,
  `onlyAGroupNewlyAcceptedTriggersTheAcks`, `theAcceptanceWatchersFirstSnapshotAcksNothingAndALaterGroupAcceptAcks`,
  `acceptingABlockedMembersDmFlushesTheHeldSeedAllTheSame`, `oneFlushReadsAcceptanceOnceForAllItsGroups`.
- `InboundPipelineTest`: `aSeedFromAQuietCoMemberIsAdoptedUnackedUntilTheGroupIsAccepted`,
  `aKeyRequestTowardAQuietSenderIsHeldWithoutSpendingTheBudget`, and the `ratchet-v1.json` replay with an accepting
  receiver.
- `SeedSendFloorTest`: the back-off curve, its cap, each drop-back, a stale ack and a root-only send.
- `OneSidedAddLabTest`: `aRoomTickToSomeoneWhoAddedUsGoesClearAndAnswersNothing`,
  `aGroupRequestsSeedIsAdoptedButUnackedAndItsTickGoesClearUntilTheGroupIsAccepted`,
  `aQuietMembersRootGossipWaitsUntilTheGroupIsAccepted`, `aKeyRequestTowardSomeoneWhoAddedUsWaitsUntilTheGroupIsAccepted`,
  `blockingAndUnblockingSomeoneWhoAddedUsMovesNeitherTheTickNorTheQuiet`, and
  `strangersWhoRaceOnRoomTicksStillMeetOnOneRoot` unchanged.
- `MaliciousForkLabTest`: `aForkThatSpamsKeyRequestsDrawsOneSeedAQuarterHour`,
  `aForkThatAcksOnlyStaleEpochsStillBacksOffItsSeedCopies`: the back-off holds against a member's key requests and
  stale acks.
- `BlePairQuietTickTest` (instrumented, two emulators over real Bluetooth): a tick for the adder's Nearby post goes
  clear and answers nothing until the user adds back.
- `IntroSyncAnswerGateTest` and `RatchetSessionsExportTest` pass unchanged.

## Companion change for knit-ios

Knit for iOS mirrors this under the same contract (`quiet-ticks`, knit-ios #66):

- the quiet test, on `RatchetEngine.SessionState.sendEpoch` and the acceptance half of its own `mayAnswer`;
- a tick seal gate refusing a quiet session (`SealGate.tick`, refusal `.quiet`), which sends the cleartext receipt;
- the held seed ack and key request, and the held seed DMs (whatever root-only or seed send iOS has).

iOS judges a group's acceptance with blocked senders dropped, where Android counts them all. That difference is in
the two answer gates, predates this change and stays; each side's quiet test follows its own gate. iOS's replay of
`ratchet-v1.json` needs the same accepted receiver as Android's.
