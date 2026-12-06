---
id: "2026-11.ry36"
slug: a-group-mesh-call-is-an-open-walkie-channel-on-its-group
title: "A group mesh call is an open walkie channel on its group"
date: 2026-11-26
topics: [calls, wire, crypto, groups]
---

# ADR 2026-11.ry36 — A group mesh call is an open walkie channel on its group

Status: Accepted (2026-11-26); in every build since 2.14.0-alpha.0 (`BuildConfig.GROUP_MESH_CALLS`, the amendment of
2026-12-01), with the field trial, a clock-skew trial and #355 still owed before a stable release

**What was observed.** The walkie (ADR 2026-10.79yb, `docs/VOICE_CALLS.md` §3.11) is 1:1 at every layer. Members of a
group in range of each other could not all hear one another's bursts. The Phase 1 spike (2026-11-25, branch
`feat/group-mesh-calls`) sent each burst as one pairwise `talk` frame per member. Its first field test overloaded Coded
PHY links, because origin airtime grew with the group. So the group frame was pulled forward: one signed `gtalk` chunk
per link at ttl 1, under the speaker's talk key, which a signed `gcall` beacon hands every member on the group's
sender-key ratchet (`crypto.md`'s group walkie entry). A desk re-run on three phones heard 30 of 30 bursts whole. The
spike still joined one fixed channel per group (`gw-<groupId>`), with nothing announcing a call. A member learned of
one only by being told, and every call of a group shared one session id, so a recording from one call named the next.

The maintainer decided on 2026-11-25:

- **Starting a group call notifies the members and never rings.**
- **Every group chunk is signed** by its speaker.
- **Chunks travel at least one relay hop** and are never custodied.

**What changed.** A group mesh call is a session of the group's walkie, announced by its members' beacons.

- **A session per call.** Whoever starts a call mints its id (`FrameId.new`, 22 characters). The group chat's Mesh
  call button joins the group's live session when a fresh beacon names one, and starts a new one otherwise. The fixed
  channel is gone. The chunk key binds the session id (`GroupTalkSeal`), and so does the beacon's sealed payload, so a
  recording from one call opens nothing in another.
- **A beacon says here or leave.** The sealed `GroupTalkKeyPayload` gains a phase `p`: 0 is here, with the talk key, and
  1 is leave, with the kid and no key. A member in a session beacons here on joining, on every new key and 4 s after it
  (a HERE that minted an epoch races its seed's DMs), then every 20 s, and leave once when it leaves, sealed then and
  never in advance, and only while a radio link is up. Each (join, kid, phase) is sealed once and re-sent verbatim, as before. A join therefore costs two
  chain steps, plus one per rekey. A session id `FrameId.new` could not have minted, a HERE without a 32-byte key and a
  LEAVE with one are refused.
- **Every phone that holds the group reads the beacons, joined or not**, from a current, accepted, unblocked member of
  a group whose thread is accepted. Each member is in one session of a group at a time: the one its newest-stamped
  beacon names. A beacon stamped at or before the member's newest is a copy or a recording, re-aired once the mesh's
  dedup forgot it (#233). It never moves the member, a HERE behind its LEAVE of the same session gives no key, and an
  older LEAVE retires only a key the member has since outlived. The app sends a LEAVE once the leave settles, so a
  member who joins again at once can stamp it after its new HERE. A LEAVE naming another key than the member's newest
  HERE of the session is therefore an earlier join's: it retires that key and older ones, and the member stays in. The
  lab's chaos sweep found a LEAVE that retired every key, which left a quick rejoiner unheard for the rest of the
  session. A session this phone is not in makes a call offer
  (`GroupCallManager.offers`), one per group: the session most members are live in, a member counting for 60 s after
  its last HERE. Ties go to the session heard longest, then the smaller id, so a member who grinds a fresh id per
  beacon never hides a call already going. Only a HERE makes or keeps an offer. A beacon is still never committed: a
  phone that joins after the first copy still opens the next one, and joining from an offer takes the keys its HEREs
  carried at once.
- **Notify, never ring.** The first beacon of a session this phone has never joined posts one heads-up on the Groups
  channel (`NotificationChannels.GROUPS`, tag `gcall:<groupId>`). It reads "<name> is on a mesh call" under the group's
  name, and a tap opens the group thread.
  - No heads-up for a muted group (`ChatMute.silences`), for one whose thread is on screen, for a session this phone
    joined or left, or twice for one session (`GroupCallAlerts`).
  - It sounds at most once in 10 minutes per group, whatever the session id; a later session replaces it silently.
  - The heads-up goes when the offer ends or this phone joins.
  - It is private on the lock screen, whose public version says only "Mesh call in a group": "<name> is on a mesh call"
    says that person is within reach of this phone now.
  - It never uses the ring channel or a full-screen intent, and it has no Join action. An intent extra that joins a
    call is one any app could send, so joining stays the thread's own button.
- **The thread shows the call.** While an offer is live, the group thread shows a band, "Mesh call · <n> in it", with
  Join. The top bar's Mesh call button does the same.
- **Glare: the session more members are in wins, and of as many, the smaller id.** A joined phone moves to another
  session of its group only once one of its members beaconed it twice, at most once a minute and three times an hour
  per group. It says leave for its old session, mints a new key and joins. Two halves of a group that started calls
  apart converge on one session as they come in range, with no round trip and no coordinator. The bounds are the design
  passes' (2026-11-26): each move seals two beacons, so a member grinding ever-smaller ids, with "smallest id wins"
  alone, could burn every joined phone's group chain until its receivers' four daily adoptions from it ran out and its
  group messages went dark for a day. With them, a day of glare spends fewer steps than one epoch holds, and a lone
  member never pulls a session of two. The call surfaces see one call throughout: its id is one this phone minted at
  the join (`GroupCallState.callId`), which the record is saved under too, never an id a peer chose.
- **A roster change rekeys.** When the group's roster changes (a member left, or came back), the phone mints a new talk
  key and beacons it once the roster has held still for 2 s, so a burst of departures mints one key. A rejoin needs one
  as much as a departure: the member's own leave dropped every chain it held, so it opens no HERE sealed before. Receivers
  keep the old kid for chunks still in flight (`KEY_OVERLAP_MS`).
  - **The rekeys are budgeted** per group: at most one a minute and two a day (`REKEY_FLOOR_MS`, `REKEYS_PER_DAY`). A
    rekey held back is due again at the next tick, and a glare move made while one is due spends it.
  - The security review of 2026-11-26 found the reason. Each rekey's HERE is the first seal after a departure's forced
    rekey, so it mints an epoch. A member flipping leave and rejoin every few seconds made every joined phone mint one a
    flip, and past four a day its receivers' adoption budget (`MAX_ADOPTIONS_PER_DAY`) darkens that phone's group
    traffic for a day.
  - Past the budget the key stays until the budget returns. A member who left meanwhile can still open the call's
    beacons. One who came back is handed each member's HERE pairwise (the amendment of 2026-11-27, below) when that
    member's key was minted while it was in the roster, or its rejoin was inside the rejoin-rekey floor; otherwise it
    hears only if it is back within a minute of the last HERE it heard, whose key its own phone kept as an offer, and
    later than that it hears no one whose budget is spent until it returns.
  - A leave and a rejoin can settle into one roster, so the rekey also follows the group's roster clock, the sum of the
    members' leave and rejoin clocks (`GroupRepository.observeRosterClock`). The leave retired the chains under the old
    HERE, so the rejoiner opens only a new one. A departure forces the group's sender-key rekey in its own
  transaction (ADR 2026-10.xgwj, `retireSendChains`), so a beacon sealed after it mints a fresh epoch. The crypto design
  pass found the seal read the roster before its lock, so a mint racing a departure was handed to the member who left.
  The seal now reads the group's row inside its own lock, in the same write transaction as the mint
  (`GroupRatchetSessions.sealGroup`'s `roster`), and leaves out the members it lists as departed, which fixes the chat
  path too. A group gone or left by then mints nothing, seals nothing and sends nothing in any form: the crypto review of
  2026-11-26 found that a null there let the chat path wrap v1 to the stale roster, and a reaction go out in cleartext,
  after a local leave, and left a keyed chain in the left group. A v1 fallback wraps to the roster the seal read. A
  departure lands in `departed` in the same transaction as its rekey, so that covers every one. A member who came back
  meanwhile is not added to that seal; the rejoin itself sends them our current seed when it is inside the rejoin
  rekey's floor (`InboundPipeline.reconcileGroup`), since nothing else would: a beacon they cannot open asks for no key,
  and our outbox row for them went with the departure. The departed member opens nothing sealed after the rekey. Blocking is local presentation (ADR 010): a blocked
  member still holds the group's chains and can open a beacon, as they can open the group's messages. A blocked or
  unaccepted member is only left out of what this phone plays. A member who comes back inside the rejoin rekey's hourly
  floor (ADR 2026-09.v6fu) is sent the current epoch's seed (under the 15-minute seed floor), which opens a HERE sealed
  while it was away. The rejoin floor bounds that, not the freshness window, which bounds only what a phone plays live:
  the first rejoin always rekeys, so the epoch it is sent was minted after its latest leave and covers less than an
  hour away, on a second or later flip within the hour. In that window it reads the chat, and the audio under the
  window's talk key if it recorded the air while out, and only a founding member, who can re-add itself, can be
  there (the crypto review of 2026-11-27). When the departure retired the chain and nothing was
  minted since, there is no seed to send; the next seal (the call layer's rekey for the rejoin) mints one for the
  restored roster.
- **A capability.** `Protocol.CAP_GROUP_WALKIE` (`0x400000`) is OR-ed into `CALL_CAPABILITIES` where the group walkie
  is wired. The group thread offers a Mesh call when the group can take the ratchet seal and at least one other current
  member's pinned profile carries the bit. It is a send-time input only, like `CAP_WALKIE`.
- **Metered per link, and relayed only once verified.** `gcall` and `gtalk` go through an `IngressBudget` of their own
  in `MeshRouter` (64 at once, 600 a minute), ahead of the signature check, as a room post does. A refused frame is
  lost, never re-served, so the budget is sized at several speakers' honest rate. The security design pass found that
  the router relays before anyone verifies (#280), so a stranger minting ids could flood junk through an honest relay
  and spend that relay's bucket at every phone downstream. A relay therefore hands on a copy of either type only once
  it verifies against the sender's key. No older build originates them, so the argument for relaying the unverified
  does not apply. That stops only a sender with no pinned key: a Sybil whose profile is pinned (one frame) still
  passes, and its relayed copies share the relay's one bucket at each phone downstream with that relay's honest
  speakers (below).
- **A record in the thread.** Leaving writes one local line into the group thread: `CallRecord.group`, the conversation
  being the group, under `call:<call id>`. It is never sent, and each member keeps its own.
- **Transcripts name their speaker.** A group session transcribes as a 1:1 session does, and each line names who spoke
  (`TranscriptLine.speaker`).
- **Phase 1's fan-out is gone.** `CallManager.onTalk` no longer routes a pairwise `talk` frame into a group session.
  The debug bridge keeps `groupjoin --es session <id>` for trials.

Rejected:

- **A ring.** It is the maintainer's call: a group call is something a member drops into, not an interruption.
- **A Join action on the heads-up.** See above: it would make joining a call something another app can ask for.
- **A fixed channel per group.** It announces nothing, and one id across every call lets a recording outlive its call.
- **A coordinator, or an offer/answer, for glare.** Each needs a round trip over a mesh that may not have one. The
  smallest id needs nothing but the beacons already sent.
- **A clear leave.** A leave in the clear would name the session to every relay. It is sealed like the beacon.
- **A seal per beacon.** It would burn a chain step every 20 s (Phase 1's crypto design pass).

**What it costs.**

- **Seals and airtime.** Two seals per join, plus one per roster change. A beacon every 20 s from each member in a call,
  one hop. A phone in range of a call it does not join opens each beacon on the peek, about one every 20 s per member.
- **What a listener learns.** Every member learns who else is in a call. A relay that is not a member learns who
  transmits and when, from the signed envelopes, as it does for every other frame, and a LEAVE from a HERE by its
  length: a LEAVE is about 34 bytes shorter, which says no more than the beacons stopping would. `k` is never padded,
  since a Phase 1 decoder would read zeros as a key. It reads no session id and no talk key.
- **What stays open.** The 60 s freshness window still bounds a replay to a phone that holds no floor for a key, now
  inside one session only. A pinned Sybil near a relay can spend that relay's walkie bucket downstream, until the bucket
  is split per sender and keyed on the proven link (#283). A recording re-aired past that minute no longer can: a relay
  hands on no copy stamped more than `FRESH_MS` from its own clock (the amendment of 2026-11-27). A member flipping leave and rejoin still forces an epoch at
  each honest phone's next chat send, since a departure's rekey has no floor (docs/GROUP_FORWARD_SECRECY.md §6.1 floors
  only the rejoin's); the call no longer adds to it past its budget. #355's packet sizes, a field trial with a member reached only through a relay, and a
  clock-skew trial gate release builds and `BuildConfig.GROUP_MESH_CALLS`.
- **What keeps it true.**
  - `GroupCallManagerTest`: offers, glare, rekey and the record.
  - `GroupTalkSealTest` and `vectors/` pin the payloads.
  - `InboundPipelineTest`: the beacon's phases and its gates.
  - `GroupTalkLabTest`:
    - an offer with no ring;
    - a burst across a relay;
    - a relay that is not a member opening nothing;
    - a departed member opening nothing after the rekey;
    - glare converging;
    - no custody rows.

## Amendment 2026-11-27 — a member who came back is handed the HERE pairwise

**What was observed.** The three-phone trial of 2026-11-27 (P7, P8, P9 in one call). P8 left the group and came back,
which spent the call's two rekeys of the day; it left again, and the others minted no key. It came back about 90 s later,
inside the rejoin-rekey floor (ADR 2026-09.v6fu) and past `OFFER_MS` after the last HERE it heard. The others logged
"sending our current seed", but the departure had retired their send chains and nothing had minted since, so there was
no seed. Their HERE, one cached group seal keyed (group, sid, kid, phase), stayed under the retired epoch, which P8's own
leave had purged. P8 opened none, was offered nothing, and its Mesh call button started a second session that glare
never merged. `GroupTalkLabTest`'s scenario (l) reproduces it ("never offered the call: 24 beacons unopened"). A
rekeyed rejoin past the budget strands the same way.

**Rejected: re-sealing the HERE on the group ratchet.** Each re-seal after a departure mints an epoch at every honest
sender, out of the four a day each receiver adopts from it (`MAX_ADOPTIONS_PER_DAY`), a budget the chat shares. A
call-only group already spends base + two rekeys; the heal would take the fourth, and the next departure would darken
that sender's group chat for the day. A bounded "re-mint once a day" variant broke
`aMemberFlippingLeaveAndRejoinMintsNoMoreThanTheRekeyBudgetAndStrandsNoChat` either way. The maintainer chose the
pairwise HERE.

**What changed.**

- **The carrier is an addressed `gcall`.** `MeshManager.sendGroupTalkKeyTo` seals the joined member's current HERE on
  the pair's DM ratchet: a signed `gcall` at ttl 1, `recipientId` the member, **no group in the envelope**, its payload a
  `ChatContent` around a v2 DM envelope in the named form. `GroupTalkKeyPayload` gains `g`, the group's id, inside the
  seal (additive: absent on every group-sealed beacon, `vectors/` `messageContentGroupTalkKeyPairwise`). It is relayed
  one hop by type and only once verified, as the group HERE is, so it reaches the member as `gtalk` does. It is never
  custodied, cast, fanned out, sent over a direct link or over LoRa: it goes out on the phone radios alone, to the member
  when a radio links it, else to every radio neighbour.
  - Not a DM `chat`, which the security design pass asked for: a chat is custodial (a day, the per-sender quota, and ADR
    016's permanent holes when it evicts real chat), and one that fails to open feeds the reset heuristic. The crypto
    design pass ruled for the `gcall`; security-reviewer confirms or disputes it in the code pass.
  - What the clear says: "M handed R a call frame". A group beacon already carries its group and its sender in the
    clear, and R beacons as soon as it joins, so this adds little.
- **Sealed only under a confirmed session** (`confirmedOnly`, judged under the seal's lock): never an X3DH init, never
  on our own unanswered reset (#290), and with no such session nothing goes in any form, no cleartext and no v1. The next
  round tries again. `RatchetSessions.sealDm`'s `guard` re-reads, inside the same `locked()` block, that this phone holds
  the group and is in it, that R is a current member, not departed, and that the call layer still owes R this kid.
- **Who and when: a window, not one send** (`call/GroupPairwise.kt`, `PairwiseWindows`, under `GroupCallManager`'s lock).
  - It opens toward R on R's own committed rejoin (`InboundPipeline.onGroupRejoin`, from `reconcileGroup`, rekeyed or
    floored; never a third party's roster, which re-adds nobody), or on a fresh HERE of R's, R current in this phone's
    roster, naming another session of the group while this phone is in one: R never heard our session's key, or never
    heard R's own leave reach us. The roster clock moves only on a member's own signed leave or rejoin, and the rejoin
    clock only in the commit that cues the window, so the cue is per member and never folded by a settle.
  - While open, each beacon round (`beaconRound`, the walkie's 20 s loop) seals R one afresh: a ttl-1 frame lost in the
    air is never re-served, an offer lives a minute, and glare needs a session beaconed twice, so repeated pairwise HEREs
    raise the member's count and a second session R already minted merges by ordinary glare.
  - It closes on R leaving the session's members, on our kid changing (a rekey, a glare move), on our leaving the
    session, after 10 minutes, or when R's budget is spent. Never on R's HERE for our session: that says R is in it, not
    that R holds our key, since R may have entered from an offer our HERE had not reached (glare counts the HEREs R
    opened). Closing there stranded R for the rest of the call, our HERE sealed on a chain R dropped; the lab sweep of
    2026-12-01 found it (`GroupTalkLabTest` (p)), and the maintainer chose to let the window run its course.
  - A window toward a member starts at most once a minute and sends at most 30 an hour per (group, member), keyed by the
    member alone so fresh session ids cannot flush the books. Sends are counted (`groupTalkKeysPairwise`).
- **Never a key minted for a roster without R.** The call layer records, per own key, the members of the roster it was
  minted for, less every one who left the roster since. A key goes pairwise only to one of them, or to R when R's rejoin
  was inside the rejoin-rekey floor, which already sends R that epoch's seed (v6fu's accepted cost). Whether the floor
  held is the rejoin's to say, never a HERE's: a window a HERE of R's opens later (a call R started on coming back)
  keeps what R's latest rejoin said, and R's next rejoin says it again. Otherwise nothing
  goes, and the accepted cost above stands: a member whose departure spent a rekey and who came back past the floor hears
  only once the budget returns.
- **The receiver** (`InboundPipeline.handlePairwiseBeacon`) takes one as `handleTalk` takes a chunk. Before any open:
  addressed to us by someone else, signed, no group in the envelope, off a phone radio, within `FRESH_MS` of our clock,
  from a sender this phone has accepted and not blocked (`GROUP_CALL_REFUSED`, as `handleTalk` refuses a chunk, so
  nobody the user blocked moves its ratchet; the crypto review of 2026-12-01), the named v2 DM form with a plain header.
  Then the peek, and the commit in its own write transaction (transaction
  outer, ratchet mutex inner). A failed open is a bare drop (`GROUP_CALL_UNOPENED`): never `onRatchetFailure`, so never
  reset evidence, a held reset or a key request (#218), and nothing is written. After the commit: `g` must be a canonical
  group id (`Conversations.isGroupId`) of a group this phone holds and has not left (nothing is created from it, #281);
  the beacon a HERE of the beacon's shape (`GROUP_CALL_MALFORMED`); the sender admitted by the group beacon's own gate by
  this phone's roster (`beaconSenderAdmitted`, never `vetRoster`'s founding rule, #364; `GROUP_CALL_REFUSED`). Then
  `onGroupBeacon`, under the frame's signed sender and `sentAt`, exactly as a group HERE; the key is zeroed after. No
  row, no custody, no ack; a copy re-aired is a consumed index.
- **One meaning per form.** A group-sealed beacon whose `gt` names a group is `GROUP_CALL_MALFORMED`; a pairwise one
  without `g` is dropped.
- **A stale copy is never relayed.** `InboundPipeline.verifiesOneHop` also refuses a `gcall` or `gtalk` stamped more than
  `FRESH_MS` from the relay's clock, either way (`ONE_HOP_UNVERIFIED`): no member takes it, and before, a recording
  re-aired later spent the relay's walkie bucket on every one of its links (security, the design pass of 2026-11-27).
- **An overhear never cancels a call frame's relay.** The trial's second bug: the router cancelled a pending relay once
  two distinct neighbours had sent the frame (`MeshRouter.DEFAULT_SUPPRESS_THRESHOLD`), so when the speaker's other
  neighbour relayed first (Dae, an older build, did), the one relay that reached a member past this phone was cancelled,
  and P7 heard 5 and 10 of P9's 13 chunks through P8. A `gcall` or `gtalk` relay is now only narrowed: each neighbour heard
  sending the frame is left out when it fires (`MeshRouter.countOverheard`), and one whose every neighbour was heard
  sends nothing. A copy's own hop counts only when it came on a link, where the sender is the link's peer: off a link (the
  side channel, a hop-less fast frame, LoRa) the hop is a claim (#283), so a forged copy naming a member never keeps it
  out of the relay, on an overhear or on the first copy (`firstHeard`), and the set holds `ONE_HOP_SPENT_HEARD_MAX` at
  most. A copy that already spent its hop arms the late relay of the speaker's own copy only when it came on a link
  (`noteSpentOneHop`), so fresh ids claimed off a link cannot flush that memo (#280); the security review of 2026-12-01.
  A frame costs at most one send per link each way, since a copy relayed here goes no further.

**What it costs.** One DM chain step per pairwise HERE, at most 30 an hour per member per joined phone, and no group
epoch. A member flipping leave and rejoin draws at most that, whatever the number of flips. Airtime: one extra ttl-1
frame per beacon round per member owed one.

**What stays open.** A relay that is a member and holds a direct link to R can still hand a pairwise HERE on over that
link (`LinkPairFilter.coMemberAddressed` admits a frame addressed between co-members, by address, not type); R drops it
unread, since it takes one off a phone radio alone, so it costs that link one frame and the relay one seal of nobody's.
Keeping one-hop types off direct links by type is the direct-links plane's. The member a pairwise HERE is addressed to
still relays it one hop, since the router knows no node id of its own: one extra frame per link of R's per pairwise
HERE, at most 30 an hour per pair, and a listener a hop further out sees the clear sender and recipient (a follow-up). A lone member in a session of its own can
still be taken by a lone hostile member's session on glare's tie rule (equal size, the smaller id), as with group
beacons before.

**What keeps it true.**

- `GroupCallPairwiseTest`: the windows, the roster rule, the bounds.
- `MeshRouterTest.anOverheardGroupWalkieFrameIsRelayedToTheNeighboursNotYetHeardAndNeverSuppressed` (with the off-link
  claims), `aGroupWalkieFrameWhoseRelayedCopyCameFirstIsRelayedOnTheSpeakersOwn`,
  `spentGroupWalkieCopiesClaimedOffALinkNeverFlushTheLateRelayMemo`.
- `InboundPipelineTest.aPairwiseHere*`, `aGroupSealedBeaconNamingAGroupInsideItsSealIsMalformed`,
  `aStaleWalkieFrameIsNeverVerifiedForRelay`, `aMembersOwnRejoinCuesTheWalkieAndAThirdPartysRosterNever`.
- `MeshManagerTest.aPairwiseHereIsSealedOnlyUnderAConfirmedSessionToACurrentMemberAndNamesNoGroupInTheClear`,
  `aPairwiseHereIsNeverSealedUnderOurOwnUnansweredInit`; `RatchetSessionsSealTest.aGuardThatSaysNoSealsNothingAndMovesNoChain`.
- `GroupTalkLabTest`: (l) the trial, healed with no epoch spent and no reset; Join minutes later; a call of her own
  started on coming back, merged by glare; (m) a leave nobody
  heard and a session of her own, merged by glare; (n) no key minted while she was out; (o) two sessions offered
  pairwise, the hostile one refused; (j) the flipper's pairwise sends bounded; (p) a member who entered before one
  member's pairwise HERE landed is still handed it.

## Amendment 2026-12-01 — an alpha ships it

**What was decided.** The maintainer turned group mesh calls on in release builds for 2.14.0-alpha.0, ahead of the
gates this record set for them (a field trial with a member reached only through a relay, a clock-skew trial, #355's
packet sizes), on a three-phone trial of the 2026-11-27 fixes before the tag. An alpha reaches testers who chose it, and
the trials it skips stay owed before a stable release.

**What changed.**

- `BuildConfig.GROUP_MESH_CALLS` (`-PgroupMeshCalls=true|false`) is the one switch: on in every build, and never without
  mesh calls, so the slim APK leaves it out with them. `di/CallWiring.GROUP_WALKIE_WIRED` is `WALKIE_WIRED &&
  GROUP_MESH_CALLS`, where it was `BuildConfig.DEBUG`.
- A release build therefore advertises `CAP_GROUP_WALKIE`, offers a group thread's Mesh call (C-3.15-2), takes `gcall`
  and `gtalk`, and relays them one hop. About › Build info lists the flag.

**Still owed before a stable release.** The field trial (a member reached only through a relay, Coded PHY at range,
loss, delay and battery), the clock-skew trial, #355, and the follow-ups the reviews of 2026-12-01 left: the member a
pairwise HERE is addressed to relays it on, and a heal now runs its window's full ten minutes (about 30 pairwise HEREs
per member per joined phone), where a proof that the member holds our key would let it stop sooner.

## Amendment 2026-12-01 — the call is a card in its thread; held time is not lag

**What was observed.** The field test of 2026-12-01 (P7, P8, P9, three calls in one group). The call worked on the wire,
and the maintainer asked for three changes before the alpha. A call showed as a pinned band under the thread's header
while on and as a line per leave afterwards, so a phone that never joined kept nothing of it and each join wrote its
own line. The call screen named the group but not who was in the call. And a member holding the talk button while
another spoke heard only the last half second of that burst: playback waits while the button is held, and once it was
up the burst was more than `GROUP_MAX_LAG_MS` (8 s) behind its arrival, so `TalkQueue` dropped or cut it (3 of P9's 4
"over the lag limit" lines).

**What changed.**

- **A card per call.** `GroupCallEpisodes`, a pure class, follows `GroupCallManager.offers` and `latest`. A call runs
  from this phone's first sight of a session of the group, offered or joined, until none has been for `GRACE_MS`
  (2 min). A glare move, a leave and rejoin, and a call started again inside the grace fold into one card. The card's
  row is a `KIND_CALL` `CallRecord` with `group = true` under `call:<id>`, an id this phone mints (`FrameId.new`), never
  a session id a peer chose, as the record's was. `GroupCallLog` writes it, an upsert, local and never sent. It stores
  who was seen in the call (`participants`), how long this phone was in it (`joinedMs`, null if never) and its end
  (`endedAt`), and refreshes `lastSeenAt` every `SEEN_STEP_MS` (1 min) while on, so a card a process death left open
  reads as ended there. Every member whose phone saw the call gets the card (maintainer, 2026-12-01).
- **Bounded.** A group opens at most `PER_HOUR` (6) cards an hour; past that a call folds into its last card, so a
  member starting call after call, or grinding session ids, cannot fill the thread. The rows are written only when what
  the card shows changes, or at the seen step while the call is on.
- **A card removed stays removed** (the security review of 2026-12-01). Only a card's first write inserts its row
  (`saveIfAbsent`); every later one rewrites the body in place (`MessageDao.updateBody`), and nothing is written into a
  group this phone does not hold or has left. A write that finds the row gone retires the card
  (`GroupCallEpisodes.retire`): nothing of that call is written again and no later call folds into it, so a card the
  person deleted, or a thread they left or deleted, never comes back with the names and times they removed. Nothing is
  written for a group this phone left (`GroupCallLog`'s `held`), whose heads-up `GroupCallNotices` already refuses. What
  its members beaconed before the leave stays for its minute: the rejoin above ("back within a minute of the last HERE
  it heard") takes its keys from it, and a lab sweep found a member coming back twice stranded without it.
- **The thread.** `ui/chat/GroupCallCard` draws the row where the call began. While the call is on (`GroupCallLog.live`,
  matched by row id) it names who is in it and offers Join, Rejoin for a phone that left, or Open for a phone in it;
  Join and Rejoin take the top bar's microphone gate and join as the Mesh call button does. Once ended it shows how long
  the call ran, when it began, who was in it and whether this phone was. The pinned band is gone (maintainer).
  `GroupCallUpkeep` no longer writes a line per leave, and `GroupCallLeft.record` became `moved`, a glare switch.
- **Who is connected.** The call screen draws `ParticipantStrip` under the group's face: this phone and each member of
  `GroupCallState.inCall` (since the amendment of 2026-12-04, `connected`), the speaker ringed, four faces and then "+N"
  (maintainer: connected members only).
- **Held time is not lag.** `HeldTime` records the spans this phone held its talk button (`WalkieTalk.hold`), and
  `TalkQueue` leaves the part of them since a burst's first chunk out of that burst's lag, so what came while this phone
  talked plays whole after the release. The credit is one press at most (`MAX_BURST_MS`, 30 s), and the talk channel
  holds about two and a half minutes of chunks, so nothing waiting is lost. Two other members speaking at once still
  play one after the other under the 8 s rule. Since nothing ages out while the button is held, what waits has bounds
  of its own whatever a sender numbers (the security review of 2026-12-01): a burst takes no chunk past
  `TalkQueue.MAX_CHUNKS` (the longest burst a receiver plays), a chunk carries at most `MAX_CHUNK_BYTES` (refused first,
  so one oversized chunk evicts nobody), and the queue holds at most `MAX_QUEUED_BYTES`, past which its oldest burst
  not playing goes.

**A pairwise HERE goes only to a build that reads one** (the crypto review of 2026-12-01). `MeshManager.sendGroupTalkKeyTo`
seals nothing to a member whose pinned profile lacks `CAP_GROUP_WALKIE`: a 2.13 phone, or a build with group calls off,
drops it unread, and each seal would cost the pair a DM chain step the receiver keeps as a skipped key for nothing. A
send refused this way is not booked against the member's budget, and the next round asks again, so a member whose new
profile arrives mid-call is handed it then. The lab's nodes say they carry the bit, as `di/CallWiring` does.

**Not done.** A card a process death left open is not reopened when the same call is seen again after the restart: the
old card reads as ended at its last sight and the call gets a new one. The lab carries no scenario of its own for the
card: it is a local view of `GroupCallManager`'s state, whose offers and sessions the lab already covers, and nothing of
it crosses the wire.

**What keeps it true.** `GroupCallEpisodesTest` (the card's life, the fold, the hourly cap, the seen step, a retired
card), `GroupCallLogTest` (with the real `GroupCallManager`; a failed write costs that write; a card whose row is gone;
a group left gets no card), `MeshManagerTest.aPairwiseHereIsSealedOnlyUnderAConfirmedSessionToACurrentMemberAndNamesNoGroupInTheClear`
(no seal for a build without the bit), `ChatCallLineTest` (each card
state in the thread), `WalkieStreamTest` (`aGroupBurstThatCameWhileTheButtonWasHeldPlaysWholeAfterTheRelease`,
`aHeldBurstResumesAfterTheReleaseAndLagOutsideTheHoldStillCounts`, 
`whileTheButtonIsHeldWhatWaitsStaysBoundedWhateverTheSenderNumbers`, `theHeldCreditIsOnePressAtMost`, `HeldTime`), and the card's and the strip's screenshots.


## Amendment 2026-12-02 — a session holds no link

A group session no longer asks the mesh to hold a link to its members (`MeshTransport.holdLink`, C-3.15-15). Its chunks
are one frame broadcast over the radios, which reaches each member over Bluetooth wherever a Bluetooth link holds it
and never over a direct link, so a held Wi-Fi Aware or direct link carried none of them. The #362 trial of 2026-12-02
measured the cost: the held links were torn down and re-raised every 8–30 s, and on the phone whose call ran over a
Bluetooth headset that churn took the inbound p95 from 2.3 s to 4–7 s (ADR 2026-10.79yb's amendment (17)). The session
still shows the best link any member's chunk would take (`WalkieTalk.linking`).

Carrying a group's chunks over Wi-Fi Aware would take a broadcast that prefers it per member and a held link that
outlasts its window. Both are still open.

## Amendment 2026-12-03 — casts through a spool

C-3.15-13's "a group session takes no casts" no longer holds where group casts are on: a member casts its own frames
through the spool into the group's scope for the members no radio reaches. ADR 2026-12.f92p records it, with the rules
that keep a member who left from hearing the call from anywhere (`docs/VOICE_CALLS.md` C-3.15-20).

## Amendment 2026-12-04 — a member whose burst plays is listed in the call

`GroupCallState.inCall` counts a member only while a HERE of hers naming the session arrived within `OFFER_MS`, but
`GroupCallManager.admit` plays her chunks under any key the session holds. On the field run of 2026-12-04 (P7 and P8 on
poor cellular, P9 on Wi-Fi, over public-1) Alex's relay socket went silent for a minute, her HEREs lapsed, and her next
burst played on the P9 while the strip showed her out of the call.

Wherever the call's members are listed, the call screen's `ParticipantStrip` and the thread's card
(`GroupCallEpisodes`), a member is now drawn from `GroupCallState.connected`: `inCall` and `spoke`, the members a chunk
of whose this session admitted within `OFFER_MS`. An admitted chunk proves what a HERE does: it carries the session's tag
under a key taken from a HERE naming the session, and a LEAVE retires that key. A member whose newest beacon is a LEAVE,
or a HERE of another session, leaves `spoke` at once; a glare move empties it. Casts (`GroupCastPolicy.Ask.inCall`,
`castUnlocked`) and the lane go by `inCall` alone: what reaches a member, and who unlocks a relay, still waits on her
HERE. Tests: `GroupCallManagerTest.aSpeakerWhoseHeresLapsedIsDrawnInTheCallWhileHerChunksPlay`,
`aLeaveOrAnotherSessionsHereTakesASpeakerOffTheCallScreenAtOnce`, and
`GroupCallEpisodesTest.aMemberWhoseHeresLapsedButWhoseBurstPlayedIsListedOnTheCard`.

## Amendment 2026-12-05 — the session's link counts the members in the call

C-3.15-15 had the session show the best link any member's chunk would take, and "any member" was the whole roster. On
the field run of 2026-12-05 (P7 and P9 together outside on cellular, P8 in the lab on Wi-Fi), Dae stayed out of the call
but came into the P8's Bluetooth range, and from then on the P8's bursts read as Bluetooth, on the call screen and in
the field log's `talk` `path`. Everyone in the call was reachable only through the relay.

The session's link and each burst's path are now read only for the members listed in the call,
`GroupCallState.connected` (`pathMembers`, used by `groupLinks` and `WalkieTalk.pathOf`). While nobody is listed yet, the
whole roster still counts, since a first listener arrives by one of the roster's ways. Nothing that is sent changes:
casts still go by `inCall`, and the radios still carry every frame to whoever is in range. Tests:
`GroupPathTest.onlyTheMembersInTheCallAreCountedAndTheWholeRosterWhileNoneIs`,
`aMemberOutsideTheCallInBluetoothRangeIsNotTheSessionsLink` and
`withNoCastsAMemberInTheCallReachedOnlyByTheRelayIsNoLinkWhateverTheRosterHas`.
