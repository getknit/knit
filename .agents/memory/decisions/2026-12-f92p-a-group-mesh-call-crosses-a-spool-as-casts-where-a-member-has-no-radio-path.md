---
id: "2026-12.f92p"
slug: a-group-mesh-call-crosses-a-spool-as-casts-where-a-member-has-no-radio-path
title: "a group mesh call crosses a spool as casts where a member has no radio path"
date: 2026-12-03
topics: [calls, spool, wire, groups]
---

# ADR 2026-12.f92p — a group mesh call crosses a spool as casts where a member has no radio path

Status: Accepted (2026-12-04); in every build since 2.14.0-alpha.1 (`BuildConfig.GROUP_CASTS`, the amendment of
2026-12-04), with three legs of its device trial still owed before a stable release (`-PgroupCasts=false` turns it off)

**What was observed.** A group mesh call (ADR 2026-11.ry36, `docs/VOICE_CALLS.md` §3.15) reaches only the members in
radio range. Its `gcall` beacons and `gtalk` chunks go over the phone radios, one relay hop, and over the call's Wi-Fi
Direct lane (ADR 2026-12.fc65). C-3.15-13 says a group session takes no casts. A member who is online but out of range
gets no offer, no heads-up and no audio, and its own bursts reach nobody. The 1:1 walkie solved the same gap with casts
(ADR 2026-10.79yb's amendments (6) and (12), `docs/SPOOL_PROTOCOL.md` §7.7): one sealed, signed frame the spool fans
out to a scope's live subscribers and never stores.

The pieces mostly exist:

- **The spool already allows it.** knit-spool's `castRefusal` refuses only the commons by scope kind (S-7.7-3), so
  a group scope casts as a DM scope does. A group has at most 8 members, so a group scope has a few dozen subscribers
  at most, under `SPOOL_MAX_SCOPE_SUBSCRIBERS` (knit-spool ADR 2026-10.fxcs). One live subscriber holding a cast
  ticket unlocks the scope for every caster (S-7.7-6).
- **The client refuses it.** `ScopeFrames.castEligible` admits a `talk` frame on a DM scope alone (C-7.7-13), and
  `MeshManager.sendGroupTalk`, `sendGroupTalkKey` and `sendGroupCallLeave` send nothing without a radio link.
- **The receive path would take it.** `ScopeSync.handleCast` finds a scope of any kind, opens the cast, checks the
  signature against the pinned key (`canCarry`) and delivers the frame with `ttl = 0` and `relay = false`.
  `InboundPipeline.handleGroupTalk` and the group form of `handleGroupCall` have no plane check. The pairwise HERE
  (`pairwiseBeaconForUs`) takes a short-range plane alone.
- **A template exists.** Group typing cues already ride the group scope as sigs (`ScopeSync.sigScope`,
  `ScopeFrames.groupCueTravels`).

**What changed.** The maintainer decided on 2026-12-03, choosing the spool before direct links:

- **A member casts its own call frames into the group's own scope, only for members the radios cannot reach.**
  - A `gtalk` chunk is cast while some member in the session (`GroupCallState.inCall`, this phone left out) has no
    radio path from this phone and is not on its lane.
  - A `gcall` HERE or LEAVE is cast while some current member of the group (`GroupCallState.members`) has no radio
    path and is not on the lane. That carries the call's offer to members who are online.
  - A radio path is `MeshManager.groupRadioPath`: a radio neighbour, or the member's own call frame (`gcall` or `gtalk`)
    come through a radio link of ours within `TalkRadioPaths.WINDOW_MS` (`callRadioPaths`). Not the 1:1 walkie's
    `TalkRadioPaths` of any signed frame (79yb amendment (12)): the lab found that a neighbour online pulls a far member's
    stored frames from the spool and passes them on over Bluetooth, which reads as that member's radio path, and a group
    session has no listener reports to catch a path that carries nothing, so the far member was never cast to. A call
    frame is never stored, so no spool feeds this evidence.
  - The rule is a pure `call/GroupCastPolicy`. A call whose members are all in range casts no chunk, as the 1:1 walkie
    casts only where it has no mesh path. It still casts its beacons while any member of the group is out of range,
    so the offer reaches members who are online.
  - The cast rides beside the radio and lane copies under the same frame id, so a receiver keeps the first copy
    (C-7.7-15). The frame is already signed (`signedOneHop`), so the cast seals `sig ‖ signed` with no second signature.
- **A lane invite never rides a cast** (the cast set refuses one, whoever casts it): a phone out of range cannot join
  the group it names, and a member who re-cast the host's invite ahead of its radio copy would have its id marked seen,
  so the radio copy would be dropped as a duplicate and the lane never joined.
- **Never cast:**
  - the pairwise HERE (C-3.15-14), still radio-only;
  - a lane invite: a phone out of range cannot join the Wi-Fi Direct group it names, so `sendLaneInvite` never casts
    one and the receiver drops one that came off a spool;
  - another member's frame: no bridging in this first cut.
- **The cast set gains a group arm** (C-7.7-13). On a group's own scope, never a pair scope or the commons:
  - the type is `gtalk` or `gcall`, addressed to nobody;
  - a `gcall` names the scope's group and a `gtalk` names none;
  - the sender is in the scope's roster, another member on the way in and this phone on the way out (as
    `groupCueTravels`).

  The DM arm is unchanged.
- **The heads-up is unchanged** (C-3.15-8). A beacon heard only by cast makes the same offer, card and heads-up as one
  over the radios, so "the members in range" becomes "the members in range or online".
- **A cast copy stays where it landed.** It is delivered `ttl = 0` and `relay = false`, as every cast is (C-7.7-14), so
  it is never relayed onto the radios. `MeshManager.laneTaken` never puts one up the lane, bridges it, or answers its
  HERE with a lane invite. A member with no Internet therefore hears a remote member only once a later bridge exists.
- **A member who left hears nothing from the spool.** ADR 2026-11.ry36 accepts that a member who left can open the
  call's beacons while a rekey is held back by its budget, and its radio range bounded that. A group scope's keys turn
  over only at the departure's re-mint (`docs/SPOOL_PROTOCOL.md` C-3.2-14), which waits up to `MINT_GRACE_MS` (6 h)
  when the preferred re-minter is away, so until then a member who left still opens every cast into the scope, from
  anywhere (the crypto and security design passes of 2026-12-03). So:
  - nothing of a group call is cast while this phone owes the group a re-mint (`GroupRootState.remintDueAt`);
  - no HERE and no chunk is cast under a talk key minted for a roster someone has since left
    (`GroupCallManager.castKeySafe`); the next rekey lifts it.
- **One supporter unlocks every caster.** On a spool that gates casts by ticket, a free member casts only while it
  holds a cast ticket there, or some member of its session says it holds one (C-7.7-9, as `CallPayload.ct` does for the
  1:1 walkie).
  - The HERE's sealed `GroupTalkKeyPayload` gains `c`, whether the sender held a cast ticket as it sealed. It is
    additive: a build with group casts writes it on every group-form HERE, true or false, so a supporter's HERE is
    as long as anyone's on the radio, where beacons are not padded; older decoders ignore it, and a payload without
    it (every earlier build's, and the existing vectors) reads as false.
  - It is set on a group-form HERE alone, never on a LEAVE or a pairwise HERE. A HERE is sealed once per (group, sid,
    kid, phase) and a ticket never reseals one, so the flag holds for the key's life, usually the whole call.
  - `GroupCallManager` keeps each member's newest flag per session.
- **A radio copy behind a cast still does a first copy's work.** The spool is often faster than Bluetooth, so an
  island member online can take a speaker's cast before its radio copy. The id is then seen, and the radio copy that
  follows is a duplicate. Three things ride on the first copy alone, and each would be lost: the one relay hop that
  reaches members two hops from the speaker; the radio-path evidence (`TalkRadioPaths`) that stops the casting, so
  two members out of each other's reach but on the radios would cast at each other for the whole call; and the Wi-Fi
  Direct lane's uplink, by which lane members with no Internet hear a speaker off the lane (the crypto design pass of
  2026-12-03). A verified cast copy of a `ONE_HOP_TYPES` frame therefore arms the radio copy in the router's bounded
  late-relay memo, naming no neighbour, as it is admitted and before it is delivered: the delivery decrypts and may take
  a while, and in the lab a radio copy that came meanwhile found nothing armed (one chunk in twelve lost to a member two
  hops out). The memo is the cast's own (`castFirstOneHop`), so a member's casts never push out the late relay a
  neighbour's spent copy armed. The pipeline's verdict on such a frame is the cast copy's, which may be a refusal (a
  member who left is still on the founding roster the cast set reads) or still running, so the lane takes the radio copy
  only from a member of its session (`GroupLanePort.admits`): a refused sender's frame is never uplinked or bridged,
  and nothing waits on the cast's delivery (the security and crypto reviews of 2026-12-03). The first copy of that id to come on a link and
  verify, spent or not, is noted as radio evidence and taken by the lane as a first copy would be, and the first with
  its hop left is relayed.
- **The walkie meter is keyed per sender on a spool.** Every remote speaker on one spool shared the one
  `spool:<url>` bucket (64 at once, 600 a minute), which several members talking at once could fill. A cast's
  signature is checked before it is delivered, so its bucket is `spool:<url>|<sender>`, in a meter of its own beside
  the radios' so spool keys never push a radio link's bucket out. The key is built from a spool source alone, never
  from a radio's `fromNodeId`, which off a link is a claim (#283).
- **A chunk nobody here can open is dropped before its signature.** One hostile member can cast junk chunks at the
  spool's rate, and each would cost every online member an Ed25519 verify. `ScopeSync.handleCast` drops a `gtalk` cast
  ahead of `canCarry` unless the call layer holds a key from its sender in a session of the scope's group.
- **Off by flag.** `BuildConfig.GROUP_CASTS` is read once as `CallWiring.GROUP_CASTS_WIRED`, and never on without
  group mesh calls. With it off nothing is cast, and a group cast received is dropped by the cast set. No capability
  bit: an older build's cast set drops a group cast unread, which costs it the bytes alone.

Rejected:

- **A scope per call**, derived from the group's scope and the session id and subscribed only by members in the
  call, so members who did not join receive no audio. A spool holds 64 scopes by default (`SPOOL_MAX_SCOPES`), a
  held bare scope cannot be evicted, and a new one may demand proof of work. Calls would fill small spools, and every
  join would cost a SUB round trip before the first chunk.
- **Casting every chunk wherever a relay can carry it.** It is simpler, but the spool would see every group call, and
  every online member who did not join would receive audio it drops.
- **Bridging in this cut.** A member online relaying casts onto the radios or the lane, and radio frames into casts,
  reaches members with no Internet. It needs a chosen bridge, as `GroupBridgePlan` chooses lane bridges, or every
  online member casts every island frame. Deferred.
- **Unlocking by evidence**, casting on a gated spool once a cast from the scope arrived through it. It needs no wire
  field, but C-7.7-9 forbids a cast the caster cannot account for, and a ticketed member who is online yet never
  casts first leaves every free member silent.

**What it costs.**

- **Data, on members who did not join.** While a remote member is in the call, each speaker's chunks reach every
  online subscriber of the group's scope, joined or not: about 1.7 KB/s while one member talks, and a CPU wake per chunk.
  A call heard by all in range costs nothing.
- **What the spool sees.** Which connections cast into a group's scope, when, and for how long. Since beacons are
  cast while any member of the group is out of range, that is most group calls' start and length, not only those a
  member joins from afar. It never sees what was said: the cast is sealed under the scope's keys and padded to 128
  bytes, and the chunk inside it under the speaker's talk key. On a build whose encoder ignores CBR (#355), a chunk's
  size still follows speech in steps of 128 bytes.
- **Members of the group learn who is a supporter,** as a 1:1 peer learns it from `ct`. A radio listener does not:
  the flag is always written, so it never changes a HERE's length.
- **The flag can be stale for the call.** A member whose ticket lapses mid-call still says it holds one until its next
  key, usually the end of the call, and free members' casts through that spool are then dropped silently (no strike,
  S-7.7-7) until a ticket holder is live there again. A member who lies costs only the free members' casts.
- **A departure can silence the spool for hours.** After a member leaves, nothing is cast until the re-mint lands (up
  to 6 h with the preferred re-minter away), and no HERE or chunk until this phone's next rekey, which a spent budget
  holds back to the next day. The radios carry the call meanwhile.
- **No pairwise HERE over the spool.** A remote member who left and came back past the call's rekey budget opens no
  HERE until the next rekey, since the heal (C-3.15-14) goes over the radios alone.

- **A member in range can stop the casts to a far member.** It opens the far member's cast and re-airs it to us over its
  own link, which reads as that member's radio path (`callRadioPaths`), and then drops our radio copy: the far member
  hears nothing from us while it keeps that up. This is #283's class (a hop off a link is a claim); honest neighbours
  no longer feed it, since a call frame is never stored or relayed from a spool.
- **Three forged copies can stop one radio copy behind a cast.** A member who opened the cast knows the id, and
  `ONE_HOP_SPENT_FAILS_MAX` failed verifies end the entry's late relay, as they already did for a link-spent copy.
  Counting failures per signature rather than per id is a follow-up.
- **One re-mint stamp covers two departures.** A second departure while a re-mint is owed leaves the stamp as it was,
  so adopting the first departure's re-mint clears it while the second leaver still opens the scope until the next
  one: it sees that casts go, when and how big, never what they carry (a HERE under retired chains, a chunk held back
  by `castKeySafe`). Pre-existing in the spool's root rules; a follow-up for them.

What stays open, in `.agents/memory/roadmap.md`: a bridge between the spool and the radios or the lane; the pairwise
HERE as a cast on the pair's DM scope; direct links for group calls.

**What keeps it true.**

- `ScopeFramesTest`: the cast set's group arm and its refusals.
- `ScopeSyncTest`: the group scope a cast takes, and the ticket gate with a member's flag.
- `GroupCastPolicyTest`: who a cast is for.
- `InboundPipelineTest`: a cast beacon and chunk are taken, and a lane invite or a pairwise HERE off a spool is dropped.
- `MeshManagerTest`: a send with only a cast goes out, and one with neither seals nothing.
- `MeshRouterTest`: a cast copy first still leaves the radio copy its relay hop, its radio evidence and its lane
  uplink, even when the radio copy comes while the cast's delivery is still running, and the spool's walkie bucket is
  per sender.
- `GoldenVectorTest` and `MessageContentTest`: the flagged HERE.
- `GroupCastLabTest`: a member online but out of range hears the call and is heard; an all-in-range call casts
  nothing; an offer reaches a member through a cast; a free member casts on a gated spool only after a flagged HERE; a
  cast first still lets an island relay reach a member two hops out; two members on the radios but two hops apart stop
  casting once each hears the other; a lane host that takes a cast first still uplinks the radio copy; a member who
  left gets no cast while the re-mint is owed; and a cast is never handed on to the radios.

## Amendment 2026-12-04 — an alpha ships it

**What was decided.** The maintainer turned group casts on in release builds for 2.14.0-alpha.1, on the three-phone
trial of 2026-12-03 (`/media/walter/data/knit-trials/2026-12-03-group-casts/RESULTS.md`): a member off the radios
heard the call and was heard through the relay with no chunk skipped, a call with every member in range cast nothing,
and an offer reached two members through the relay alone within 4 s. The legs that need a fourth phone were not run.
An alpha reaches testers who chose it, and those legs stay owed before a stable release.

**What changed.** `groupCastsInRelease` defaults to on, so `BuildConfig.GROUP_CASTS` follows `GROUP_MESH_CALLS` in
every build (off in the slim APK with it); `-PgroupCasts=false` still turns it off. A release build casts a member's
own `gtalk`, HERE and LEAVE into the group's scope as C-3.15-20 says, and takes the group casts it receives.

**Still owed before a stable release.** The trial's three unrun legs: a departure, then no cast until the re-mint; a
cast first at the relay while a radio relay reaches an offline member; a lane host taking the cast first. And the two
follow-ups the trial filed: #380, a call started by a member without a ticket is never offered to a remote ticket
holder on a gated relay; #381, a cast a member's ticket unlocks goes out on every relay the phone is on.

## Amendment 2026-12-05 — a beacon goes to a gated relay without the unlock (#380)

**What was observed.** A member who starts a call is alone in it, so no member's HERE has said it holds a cast ticket.
On a relay that gates casts by ticket, the HERE of a starter without one was never cast. A member online but out of
range who held a ticket, and was subscribed to the group's scope on that relay, got no offer and no heads-up, though
the relay would have carried the cast: knit-spool unlocks a scope for every caster while any live subscriber of it
holds a cast ticket (S-7.7-6). The trial of 2026-12-03 showed it: P7, with no ticket, started a call and P9, holding the
ticket and off the radios, had no offer for 60 s, while with P9 starting the others had it within 4 s. The field showed
it on 2026-12-04: P8, holding a files-only ticket, started a call, and P9 got nothing until it started its own. A call
reached a remote supporter only when that supporter started it.

**What changed.** A `gcall` HERE or LEAVE goes to a relay that gates casts by ticket whether or not this phone or a
member of its session holds one. A `gtalk` chunk keeps the rule. The relay carries the beacon while some subscriber of
the scope holds a ticket there and drops it silently otherwise: it never answers or strikes a dropped cast, and it
checks the ticket before its rate buckets, so a dropped beacon spends none of their tokens (knit-spool
`SpoolServer.castRefusal`, S-7.7-7). The remote supporter gets the offer and joins, and its HERE carries `c`, which
unlocks the chunks as before.

- `ScopeSync.canCastGroup` takes `beacon`, which `MeshManager.groupCasts` sets for a HERE or LEAVE.
  `ScopeSync.castGroup` reads it off the frame's type, since the cast set's group arm admits a `gcall` only as one of
  the two.
- Every other gate on a beacon holds: the re-mint (`remintDueAt`), a key a leaver holds (`castKeySafe`, on a HERE), and
  a member out of radio range to cast for.
- `MeshManager.groupCastsNow`, which labels a member's path on the call screen, keeps the chunk rule: it says whether
  voices cross.
- C-7.7-9 and C-3.15-20 say so. No wire change, no field, nothing on the spool.

The other ways out were weighed and set aside:

- Keeping each member's last `c` and unlocking beacons while some member is known to hold a ticket: the record goes
  stale as tickets lapse, and a missing one keeps the gap.
- Having the relay say a scope is unlocked: a knit-spool and wire change, and it tells every subscriber whether one of
  them holds a ticket.
- Keeping the rule as a documented limit: in a group with one supporter, a call another member starts would never reach
  that supporter while away.

Unlocking by evidence stays rejected for chunks, for its own second reason: a supporter who is online yet never casts
first would leave every free member silent.

**What it costs.**

- While no supporter of the group is subscribed, one dropped beacon per relay every 20 s, a few hundred bytes, from
  each member casting beacons, for the length of the call. A phone on several relays pays it on each (#381's shape). A
  LEAVE seal can go unheard.
- A relay that gates casts now sees every call in a group whose scope it hosts whenever a member is beyond the radios
  and the lane, whatever anyone's tickets: its start, its cadence and its end, and which connections and addresses
  cast into it, as a relay that gates nothing always did. Before, it saw a call only when the caster, or a member in
  the session, held a ticket, and most phones hold none. It sees this whether it carries the beacons or drops them; it
  counts the drops by reason (`CastDrop.TICKET`), logs nothing about a cast, and sees nothing sealed inside one. Every
  gated relay the phone is on that hosts the scope learns it, not one (#381's shape), and an observer on the network
  path sees a few hundred bytes to the relay every 20 s for the length of the call.
- No receiver opens more than before. The relay's rule decides what fans out, as it already did for a client that
  ignored the client-side gate.

**What keeps it true.**

- `ScopeSyncTest`: on a gated spool, a member holding only a files ticket casts a beacon without the unlock and no
  chunk; the spool drops the beacon while no subscriber holds a cast ticket and carries it once one does.
- `GroupCastLabTest`: a call started by a member without a ticket reaches a remote ticket holder through a gated relay,
  who joins, unlocks the chunks, hears and is heard; with no ticket holder, the beacons go up and are dropped and nobody
  remote is offered the call.

**Still owed.** The device trial: on public-1, P7 with no ticket starts a call while P9, holding the ticket, is off the
radios; P9 gets the offer and the heads-up, joins and hears P7.

## Amendment 2026-12-05 — the call screen says when the relays won't carry the call

**What was observed.** On a gated relay with no ticket in the call, three members apart from each other each saw "1 in
the call" and "No radio link to anyone in the group yet". The "yet" promised a link the relays would never make, and a
call with some members in range said nothing about the rest. The members took the call for broken.

**What changed.** The maintainer chose a notice on the group call screen, "Members out of range can't hear this call",
that opens the reason, as a photo the relays will not take opens its own (C-3.15-21). It covers two reasons: a relay
hosting the group gates casts by ticket and nobody in the call holds one, and none of the group's relays carries casts.
It shows while some current member has no radio path and is not on the lane, and it stands in for the "no radio link
yet" notice when no member is in range. It never shows while a re-mint is owed or the talk key is one a leaver holds,
which no ticket would lift, and it leaves the case of no relay connected to the existing notice.

- `ScopeSync.groupCastReach` says, per connected spool hosting the group's scope, whether a chunk would cross it and,
  if not, whether its ticket gate or its lack of casts is why; the best spool wins.
- `GroupCastPolicy.relayGap` is the rule, pure; `MeshManager.groupRelayGap` asks the spools first, lock-free, and reads
  the group's row and the re-mint only when a spool is the reason.
- `WalkieTalk.relayGap` (`groupRelayGaps`) looks again every 5 s, and only while the call screen collects it; the
  screen's `RelayGapNotice` shows it.
- The dialog names Knit Anywhere as ADR 2026-10.fm8z allows a perk string to: no platform, price or link.

**What it costs.** Five strings in every shipped locale, machine-translated and owed a native review. Members learn
from the notice that nobody in the call holds a ticket, which each HERE's `c` already told them.

**What keeps it true.** `GroupCastPolicyTest` (the rule), `ScopeSyncTest` (each reach and the best spool winning),
`GroupCastLabTest` (the gap on a gated relay, gone once a ticket holder joins), `CallRelayGapNoticeTest` (the notice in
place of "no radio link yet", its two reasons, never in a 1:1 call) and the `CallScreenWalkieGroupRelay*` screenshots.
