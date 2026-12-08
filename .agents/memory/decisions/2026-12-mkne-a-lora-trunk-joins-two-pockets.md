---
id: "2026-12.mkne"
slug: a-lora-trunk-joins-two-pockets
title: "a LoRa trunk joins two pockets, and the operator answers for the band"
date: 2026-12-07
topics: [lora, mesh, airtime, custody]
---

# ADR 2026-12.mkne — a LoRa trunk joins two pockets, and the operator answers for the band

Status: Proposed (2026-12-07). Nothing is built and no wire byte moves. It would carve one exception to ADR
2026-10.rp3s (the board airs only its user's own frames) for an explicitly paired pair of boards, and would take
ADR 067's own-slot setup past US and ANZ. Until it is accepted both stay the law as written.

**Context:** Two pockets of Knit users, each joined over BLE and Wi-Fi Aware and mostly stationary, sit too far apart
for the phone radios. One member of each holds a LoRa board, the two boards hear each other, and no other LoRa
infrastructure is in range or wanted. Today only the two board holders' own traffic crosses: an own one-packet room
post and compact DMs between the two of them (ADR 2026-10.rp3s, ADR 2026-10.x9fa). Every other member's frames wait
for a link or the spool, and group chat never crosses (ADR 2026-09.6ww7).

ADR 044 built this once as a bridge and ADR 2026-10.rp3s removed it. Carrying a pocket-mate's frame was not what
failed. Doing it as a flood on the shared band was: an election among gateways nobody had named, OFFER gossip and a
backfill to learn what the far side lacked, and five airtime buckets to ration all of it inside a 45 s per 15 min
politeness budget. The 2026-10-04 field walk queued 53 room posts and aired 11 with the band idle. Each of those
mechanisms answered a question this topology does not ask. There are exactly two boards, their operators name them,
and where the region has room they sit on a slot of their own.

ADR 067's own-slot setup is the other half, and it stops at two regions. `LoraSlot` places a slot only in US and ANZ,
because a slot is a transmit frequency and Knit's own band table knows only those two exactly. Everywhere else the
setup refuses (`ProvisionResult.NoDedicatedSlot`).

**Decision:** A **trunk** is a second mode of the LoRa plane: two boards, paired by their owners, that carry frames
between their two pockets on behalf of every member. It is a link between two named parties, not a flood plane, and
nothing of ADR 044's election, gossip or buckets returns. The sections below are the rules. The alternatives are at
the end.

## The pair

- **The owners pair the boards, and nothing elects one.** Both owners are pinned contacts whose profiles name a board
  of the same kind. One invites, the other accepts, in a sealed DM-form control frame that travels by any DM path
  the two already have (a link when they meet, the spool, or the compact LoRa DM while both boards share a slot).
  The invite carries the inviter's region code, modem preset and the slot it derived. The accepter refuses a
  mismatch by name instead of writing anything, so a half-matched pair is told so at pairing and does not look like
  being out of range (ADR 067's "nothing detects a half-converted fleet" residual, closed for the trunk).
- **A capability bit gates the invite.** A profile bit says a build can answer a trunk invite, so an older build or
  an iOS peer is never invited. The control frame and the bit are additive and follow `docs/WIRE_COMPAT.md`.
- **One trunk per board, exactly two boards per trunk.** A second board in a pocket is an ordinary endpoint under
  ADR 2026-10.rp3s. Unpairing by either owner ends the trunk on both sides and leaves each board where it is; the
  way back to the shared slot is ADR 067's `ProvisionMode.SetupShared`. Knit never moves a radio back on its own,
  because every radio write reboots the board and a flapping pair would be worse than a dark one.

## What crosses

A frame crosses byte-exact in the compact or transcoded form the plane already uses (`FastFrameCodec`,
`FrameTranscoder`), so its author's signature verifies on the far side unchanged and no mesh wire byte moves. What the
far board hears goes through the router, custody and the short-range relay as every heard frame does today.

- **Always:** a Nearby-room `chat` of any length the fragment ceiling admits.
- **By recipient:** a DM-form frame (a DM, its ✓✓, a reaction, a reset, a seed, a key reply, an intro) whose
  `recipientId` is on the far roster.
- **Group-form:** a group `chat`, `groupupdate` and `groupleave`. A relay that is not a member cannot read a group's
  roster, so in Stage 1 these all cross, ranked behind DMs and the room. A demand filter is an open question.
- **Profiles:** the newest profile of each near-pocket author, at most once per `PROFILE_REPUBLISH_MS`, so a far
  member can verify and show a stranger. No `keyreq` crosses; the profile is pushed, not asked for.
- **Never:** a blob or any part of one, `blobreq`, `keyreq`, `typing`, a call, a cast, a `link` signal, an app-update
  control, and a room ✓✓ on its own (ADR 2026-10.rp3s's rule stands: a reader's tick per room post is the traffic
  that drowned the bridge). A message with an attachment crosses as its frame; the picture waits for a link.
- **The two owners keep the compact door.** A DM, ✓✓ or DM reaction between the two owners rides ADR 2026-10.x9fa's
  compact unicast as now and is not also trunked.

**The roster** is the one piece of control traffic. Each side sends the set of peers its pocket serves as 4-byte id
hashes (the top 32 bits of `StoreDigest.hash64`, as ADR 044's OFFER used), on change and at most a few times a day.
A hash collision sends one DM across that had no reader there, which costs a packet and nothing else. A far-roster
member is trunk reach and never nearby (ADR 2026-09.2ajk).

## The queue

- **The outbox is a view of custody, not a second store.** A frame is owed to the trunk when custody holds it, the
  rules above admit it, it did not arrive over the trunk, and the peer has not acknowledged it. It stays owed for
  custody's 24 h, so a board that was off for the afternoon catches up when it returns. The 15-minute freshness
  rule (`LoraFramePolicy.FRESH_MS`) does not apply on the trunk.
- **The far phone acknowledges, not the far board.** Each side numbers what it sends and the peer returns a
  cumulative acknowledgement with a short bitmap, riding its own traffic or alone after a hold. Only that releases a
  frame. A firmware routing ACK means a board heard a packet; the phone behind it may be disconnected, and the
  plane has read a transmission as a delivery before.
- **Two ranks, as today.** Control and DM-form frames dequeue before room, group and profile frames. Every gate is
  asked at enqueue and again before the first byte (ADR 2026-09.5dt2).
- **The trunk stands down when something better joins the pockets.** While the two owners hold a live link or a
  connected spool hears the peer inside `SPOOL_COVER_MS`, custody syncs there and the trunk airs nothing. A DM whose
  recipient the spool covers does not cross (`coveredByInternet`).

## The seal

Every trunk packet is sealed and authenticated under a key derived from the two owners' existing pair secret, with a
label of its own. Firmware encryption is not relied on. A relayed DM's envelope names its sender and recipient, and
the Knit channel key is one any Knit build derives, so without the seal a listener could follow who writes to whom
across the trunk; and only the paired peer may inject a roster or an acknowledgement. The construction, its nonce
rule and its byte cost are the crypto owner's, in the stage that builds it. A board in ham mode is refused: the
firmware sends in the clear there because amateur rules forbid obscured traffic, and a trunk is sealed by design.

## The band is the operator's

A trunk is defined by its key and its two boards, never by a frequency. It therefore runs in any region, on whatever
the two operators set alike, and Knit's part is to stay inside what the board reports. The operator answers for the
law where they are. Knit's limits are best effort and say so.

- **Knit writes one radio field at most.** It never writes the region, the transmit power, `override_duty_cycle`,
  `override_frequency` or, in Stage 1, the modem preset. The region on the board is the operator's statement of
  where they are. An `UNSET` region is refused, since the firmware runs it on the US band.
- **The firmware's region table is the band authority.** `LoraRegion` grows a row per firmware region (band edges and
  the profile's spacing and padding), copied from `RadioInterface.cpp` at a named firmware tag and pinned by a test,
  in place of ADR 067's rule that Knit must know the law's band itself. The trunk slot is then
  `hash(trunk id) % numFreqSlots`, skipping the region's stock slot where there is another, by the same arithmetic
  the firmware uses. Two trunks in range land on different slots more often than not, where every ADR 067 fleet
  shares one.
- **The firmware is asked to confirm.** Firmware v2.8.1 (`RadioInterface.cpp`, the `channel_num > numFreqSlots`
  check) rejects a slot past the band and rewrites it to a default. Knit reads the field back after the write and
  refuses the setup if it changed. A firmware older than that check gets no slot move.
- **No room to move is not a refusal.** In a region with one slot at the board's preset (EU_868 is 869.4 to 869.65
  MHz, one 250 kHz slot), where the firmware hops (`MY_919`), or where the operator set `override_frequency`, Knit
  moves nothing and the trunk shares that frequency under its own seal.
- **The budget is the lower of the board's duty and the operator's.** The allowance is the region's duty as the
  firmware reports it (ADR 2026-10.ug4a), times `LoraAirtime.SAFETY`, and an operator cap may lower it and never
  raise it. The politeness ceiling lifts only on the slot Knit derived for this trunk (ADR 067's 2026-10-22 rule,
  kept); on a shared or hand-set frequency it stands. On a MeshCore board, whose firmware knows no region, the duty
  is `LoraBand`'s row, and where no row holds the channel the operator states the duty (default 1 %) instead of the
  trunk reading `LoraBand.STRICTEST_PERCENT` and being dead in most of the world.
- **Trunk packets leave with `hop_limit` 0, written out.** On its own slot there is nobody to repeat them. On a
  shared frequency a stranger's board would otherwise repeat sealed packets against its own duty. The field is
  stated on the send site, since an omitted one is a 0 nobody chose (2026-09-04).
- **The setup says whose responsibility this is, once per board.** Before the first write the operator confirms that
  the region is right for where the board is and that frequency, power, duty and carrying other people's sealed
  messages are lawful for them there. The screen shows the estimated capacity for their region and preset.

What that buys, as arithmetic on `LoraAirtime`'s constants and the 1,655 ms measured for a 255-byte LongFast packet
(2026-09-01), not as a field result:

| Region duty | Air per 15 min | Full packets per 15 min |
| --- | --- | --- |
| 100 % on the trunk's own slot (US, ANZ, JP, IN, KR and others) | 450 s | about 270 |
| 10 % (EU_868, EU_433, TH, UA_433) | 45 s | about 27 |
| 2.5 % (EU_866) | 11 s | about 6 |

Both directions share one half-duplex channel, and each board's routing ACKs spend its own allowance. In a 10 %
region the trunk carries conversation and little history; a faster preset is the lever there and stays the
operators' choice until a later stage.

## Alternatives

- **Retune the bridge.** ADR 2026-10.rp3s answered this: forty ADRs of rationing, each exposing the next starvation.
- **Make the far owner a custody neighbour on the LoRa child.** This is what a reader reaches for first, since
  `ForwardSync` already converges two nodes. Its digest exchange and pulls assume a link that carries kilobytes a
  second and is free to ask on; the trunk has about 70 bytes a second at best and pays for every question. One peer
  and a per-frame acknowledgement need no set reconciliation.
- **A manual "Forward over LoRa".** Still worth having on the shared band (`roadmap.md`), and no answer to a pocket
  that should simply stay joined.
- **Keep Knit's own band table and add regions as they are sourced.** That is Knit claiming to know each country's
  law, and `LoraBand`'s KDoc already marks every EU edge "to check". The firmware's table is what the board will
  transmit on whatever Knit believes.

## Consequences and limits

- **The exception to ADR 2026-10.rp3s is one clause.** `LoraFramePolicy.airs` gains "or the trunk admits it", true
  only while a trunk is paired and its peer is the destination. A board with no trunk behaves exactly as now.
- **A trunk board leaves the shared slot** wherever it has somewhere to go: no Meshtastic room, no auto-reply, and
  no compact DM to any board holder but the peer.
- **Two trunks in one pocket transit.** Nothing on the wire says how a frame entered a pocket, so a pocket holding
  boards of two different trunks passes frames from one far pocket to the other, and three pockets in a ring spend
  air on frames the router then drops as seen. The premise here is two pockets; a hop bound is an open question.
- **A group nobody on the far side belongs to still crosses** until there is a demand filter.
- **A room post that crossed shows no ✓✓** from far readers unless a link or the spool brings it.
- **Law Knit cannot see.** The firmware's duty figure is 100 % in regions whose rules add listen-before-talk or dwell
  limits (JP, KR). Knit does not model those. The operator cap and the consent step are what stand there.
- **Guards owed with the build:** `LoraFramePolicyTest` (nothing relayed airs without a trunk; the never-list holds on
  one), a trunk policy test for the queue (release only on the phone's acknowledgement, the covers, the re-ask at
  send), `LoraSlotTest` against the copied region table, `LoraAirtimeTest` for the three duty rows and the operator
  cap, and a `mesh/lab/` two-pocket scenario ending in `assertConverged`.

## What must be shown first

1. **Sizes.** The compact size in packets of a group post, a `groupupdate`, a group seed, a reset, a profile and a
   signed DM, classical and post-quantum. The plane's ceiling is three packets (681 B); the trunk's is set from this.
2. **The lab.** Two pockets of three phones joined only by the trunk converge, including a far board off for an hour
   and either side restarted, with a group whose members span both.
3. **The firmware.** The read-back after a slot write, the oldest version that validates it, and whether a trunk is
   cheaper with firmware `want_ack` or with the phone's acknowledgement alone, measured on two boards.
4. **A 10 % ledger.** The EU budget shown over the fake air. An on-air EU run waits for an operator who is there.

## Open questions

- **A group demand filter.** Options: the far side lists group ids its pocket has authored or acknowledged in, or
  none and the cost is accepted.
- **Order within the lower rank.** Oldest first drains history in order; newest first keeps a live conversation live
  after an outage. The group ratchet's skip window decides how far out of order a group's frames may arrive.
- **The pacing gap.** `LoraPacePolicy`'s 3 s between packets caps a 15-minute window near 190 packets, below the
  450 s allowance. Whether it can shrink on the trunk depends on the firmware's queue.
- **How the roster is fed.** Peers this phone linked with, or also authors it only relays for, and over what window.
- **A named repeater.** One board on a hill between the pockets would need `hop_limit` 1 and its air booked.
- **Writing the preset.** Whether a later stage proposes a faster preset from measured SNR, in both boards at once.
- **MeshCore and iOS.** Stage 1 is Meshtastic on Android behind a `LORA_TRUNK` build flag, off in release.
