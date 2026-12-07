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

**Amended 2026-12-05 (#387):** the accept hook fires for every way a group becomes accepted, not only the user's
Accept, and answers each member's held init first. Its trigger is the answer gate's group rule, equal and never wider. An
accept other than the user's own acks and flushes only the members whose row was never sealed on. See the amendment below.

**Amended 2026-12-07:** the accept pass skips a member's ack that the pipeline sealed at the same epoch for the same
adoption (`SeedAckLedger`). See the second amendment below.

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

## Amendment 2026-12-05 — every way a group becomes accepted runs the accept hook (#387)

**What was observed.** The hook above ran only for a group id newly in the user's accepted set. A group accepted another
way ran nothing: a contact's first post in it, our own first write there, a DM accept of someone who had posted there, or
a group already accepted whose row was pinned later. The answer gate's group clause (ADR 2026-11.sc3w) reads all of those,
but nothing asked it again. The chaos sweep found the strand (`LinkBesideRadioLabTest`, seed 47491938832, 2 of 20 runs):
Alice creates a group with Bob and Carol and posts. Bob adopts her root and echoes it to Carol, a stranger to him, so his
root gossip seals an X3DH init. That echo reaches Carol before anything of Alice's, so Carol pins the group from its roster
with no message in it, and the gate holds her answer to Bob. Alice's post then accepts the group through its sender, and
Bob stays an unconfirmed initiator. On a link the 60 s re-offer heals it. Over a relay only a later seal of either, or Bob's
profile pinning again, heals it, and until then the pair has no DM scope there.

**What changed.**

- **The trigger is the gate's group rule.** `MeshManager.watchContactAcceptance` keeps `AcceptanceInputs.acceptedGroups`.
  It holds the active (not left) groups that `Conversations.isAccepted` accepts (`acceptedGroupsOf`), read over the
  accepted set, the verified peers, the conversations the user wrote in and each group's kind-0 senders. Blocked senders
  are included, as `MessageDao.sendersIn` includes them. That is `AcceptanceSnapshot.isAcceptedGroupMember`'s rule over the
  same reads, equal and never wider: a trigger that counted a group before the gate did would spend its one firing on a
  refusal, and the held answer would strand exactly as before (the crypto design pass). A group newly in that set runs
  the hook. It replaces "a group id newly in the accepted set". The inputs keep only the derived set, never the rows, so a
  message, a photo or a roster clock that moves no group's acceptance runs no pass.
- **The answer goes first.** For every member but us, departed members included because the gate counts them, the hook
  first calls `IntroSync.onAccepted(member, mayRegister = false)`. An owed init is then answered as the open path would
  have answered it, before the ack and the flush seal on the row (ADR 2026-11.sc3w's amendment of the same date).
- **Who is acked and flushed.** The user's own Accept of the group in this pass acks and flushes every member not
  departed, as revisions 6 and 7 did, a duplicate ack included. Any other way in acks and flushes only a member whose row we
  have never sealed on (`RatchetSessions.neverSealed`). `MeshManager.neverSealedMembersOf` reads that set once per
  watcher pass, for the members of every group newly accepted in it other than by the user's own Accept, before anything in the pass seals: the DM half's
  answers, the held-seed flush, and each group's own answer. Only toward such a row were we
  quiet, so only there the ack was surely held (an ack is a seal) and the flush owed. Toward a row we have sealed on, the
  ack most often went at adoption: in a contact's new group every member that isn't quiet toward the sender acks there.
  Our own write sends our seed itself. Acking or flushing again would cost every member a sealed DM per sender for every
  contact's group, and a creator a second seed copy per member on its first post (`MaliciousForkLabTest`'s seed counts).
- **The first snapshot answers too.** `start` delivers backlog before the watcher's first emission, a group accepted
  while the mesh was stopped is no change either, and IntroSync's debts live in memory. So the first snapshot hands each
  member of an accepted group whose row we hold as an unanswered responder (`!weAreInitiator && sendChainKey == null`, the
  DM half's own guard) to `onAccepted`. It still acks and flushes nothing.
- **One member's failure costs that member alone.** The answer, and the ack with the flush, each run in their own
  `runRound`: the watcher has already moved its snapshot on, so a throw that dropped the rest of the pass would never be
  retried.

**What it costs.**

- **Three more always-on Room flows** under the watcher, for the life of the mesh session: the group rows mapped to the
  active ids; every group's senders (`observeGroupSenders`, an index-only `GLOB` range over `(conversationId, kind,
  senderId)`); and the conversations we wrote in (`observeConversationsIAuthoredIn`, which `loraBoardMap` already holds open
  while a board is set, and which reads rows). Each re-runs on a write to its table. `distinctUntilChanged` on each input
  and on the derived set keeps a write that moves no group's acceptance from running a pass.
- **A held ack behind an earlier seal still waits.** A member whose ack was held while we were quiet, and to whom we
  sealed before the accept's pass (a DM ✓✓ to their DM), is not acked by an accept other than the user's: their ack
  follows the sender's next re-send, as it did before this amendment. A seal the pass makes itself does not count against
  them. A DM accept of someone who posted in a request group answers them in the pass's DM half, before the group hook
  runs, but the never-sealed set was read before that answer: the poster's held ack goes at once, beside the answer. A
  member two groups accepted in the same pass share is acked in each, though the first group's answer sealed on their
  row (#387's follow-up, from the crypto review).
- **Our own first write in a request group answers but acks nothing.** It fires the hook, but the write's own seed
  distribution has already sealed every member's row. So it acks and flushes nothing, and it answers a held init with an
  intro beside the seed that already confirmed the member: one sealed profile per such member, once.
- **The known waits above narrow.** A group accepted by a known sender's post, by our own write or by a DM accept of a
  poster no longer waits on a watcher that cannot see it for its held answers, and the DM accept of a poster no longer
  waits for that poster's held ack either. A group accepted while the mesh was stopped still waits for the
  sender's next re-send for its ack; its held answers go on the first snapshot.
- **Android only.** No wire byte moves and the `quiet-ticks` contract is unchanged. knit-ios has its own accept watcher;
  whether it misses the same paths is a follow-up there, not part of this change.

Regression:

- `MeshManagerTest`: `theAcceptedGroupsAreTheAnswerGatesGroupRuleOverEveryWayAGroupIsAccepted`,
  `aGroupAcceptedByAContactsPostAnswersAMembersHeldInit`, `anExplicitGroupAcceptAnswersAMembersHeldInitWithNothingElseDue`,
  `anAcceptOtherThanTheUsersAcksAndFlushesOnlyAMemberWhoseRowWasNeverSealed`,
  `acceptingThePostersDmAcksTheirHeldSeedInTheGroupItAccepts`,
  `theFirstSnapshotAnswersAMembersHeldInitInAGroupAlreadyAccepted`, and
  `theAcceptanceWatchersFirstSnapshotAcksNothingAndALaterGroupAcceptAcks` (its group row now observed).
- `GroupAcceptAnswerLabTest` (each failed before the change, at the pair's confirmation):
  `aCoMembersInitOpenedWhileTheGroupIsARequestIsAnsweredWhenAContactsPostAcceptsIt` (the medic's forced order),
  `aCoMemberNeverLinkedToUsIsAnsweredWhenAContactsPostAcceptsTheGroup` (Bob and Carol never linked, so no re-offer between
  them can pay it) and `aCoMembersInitOpenedBeforeARestartIsAnsweredWhenTheBacklogAcceptsTheGroup`.
- `CustodyLabTest.aDmSentAfterASeedAckFromACardOnlyContactShowsNoTickFromItsReceipt` and `MaliciousForkLabTest`'s seed
  counts pass unchanged: a row pinned into a group already accepted, and a creator's own first post, send no second ack
  or seed.

## Amendment 2026-12-07 — the accept pass does not repeat the adoption's own ack (#387's regression)

**What was observed.** Since the amendment above, a group the user accepted before its seed landed enters the watcher's
accepted set only when the seed's own roster pin commits its row. That pass reads the never-sealed members at its start,
while the pipeline's post-commit ack, its gate now open, seals beside it. When the read came first, both acked the same
epoch: one sealed DM too many on the member's chain (`CustodyLabTest.aDmSentAfterASeedAckFromACardOnlyContactShowsNoTickFromItsReceipt`,
seed 297809768, every shard since f0b1bf1c7).

**What changed.** `SeedAckLedger`, in memory, records per (group, sender) what became of the pipeline's ack of its latest
adoption: sealed at an epoch, held (quiet), unsealable, or unknown. The pipeline takes a ticket for every `CTL_GROUP_KEY`
before the seed can pin its roster or commit, never inside the transaction, and settles it when the ack's seal returns, or
on any other exit. Before its ack line, the pass waits for every ticket in flight for that member, holding nothing, and
skips its ack only when the last settled outcome is a sealed ack at exactly the newest mint's epoch it would ack. A held,
unsealable or unknown ack, or no record, acks as before; a seed merely in flight never suppresses the pass's ack. The
user's own Accept takes the same skip, so the duplicate ack its revisions 6 and 7 allowed is avoided when the record shows
that epoch sealed. The pipeline's ack is never suppressed: every re-sent copy of an unacked seed is still acked there. The
flush is not gated. A record goes when the pass reads it and when its group leaves the active set; a restart loses them,
which leaves the pass on the rule above.

**What it costs.** The acceptance collector waits, for each member it would ack, on that member's seeds in flight in the
pipeline: one commit and one seal at most. Nothing on the wire moves.

Regression: `SeedAckLedgerTest`; `MeshManagerTest`'s `thePassWaitsOnASeedInFlightAndAcksOnceWhenItsAckWasHeld`,
`theSeedWhoseCommitAcceptsTheGroupIsAckedOnceInEitherOrder`, `aSealedAckAtAnotherEpochDoesNotStopThePassesAck`,
`aSeedThatNeverCommitsDoesNotHoldThePass`; `InboundPipelineTest.eachAdoptedSeedsAckIsSettledForTheAcceptPass`;
`CustodyLabTest.aDmSentAfterASeedAckFromACardOnlyContactShowsNoTickFromItsReceipt` unchanged.

## Companion change for knit-ios

Knit for iOS mirrors this under the same contract (`quiet-ticks`, knit-ios #66):

- the quiet test, on `RatchetEngine.SessionState.sendEpoch` and the acceptance half of its own `mayAnswer`;
- a tick seal gate refusing a quiet session (`SealGate.tick`, refusal `.quiet`), which sends the cleartext receipt;
- the held seed ack and key request, and the held seed DMs (whatever root-only or seed send iOS has).

iOS judges a group's acceptance with blocked senders dropped, where Android counts them all. That difference is in
the two answer gates, predates this change and stays; each side's quiet test follows its own gate. iOS's replay of
`ratchet-v1.json` needs the same accepted receiver as Android's.
