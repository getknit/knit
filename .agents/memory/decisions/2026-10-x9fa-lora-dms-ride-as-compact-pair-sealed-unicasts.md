---
id: "2026-10.x9fa"
slug: lora-dms-ride-as-compact-pair-sealed-unicasts
title: "LoRa DMs ride as compact pair-sealed unicasts"
date: 2026-10-29
topics: [lora, crypto]
---

# ADR 2026-10.x9fa — LoRa DMs ride as compact pair-sealed unicasts

Status: Proposed (2026-10-29). The LoRa half (Stage 2a) and the crypto half (Stage 2b, below: the seal, the
`lora_direct_seen` table, delivery, the offers in `MeshManager` and the deletion of `MeshTransport.longRangeFanout`).

**Amended by ADR 2026-12.ajfq (2026-12-04):** `sealCtl` has a tick mode beside `sealAnswer`'s answer mode. Given the caller's acceptance read, it refuses a responder row it has never sealed on toward an unaccepted peer (`AnswerSeal.Quiet`), and the caller sends its cleartext form. The DM ✓✓'s answer mode is unchanged.

**Amended by ADR 2026-11.gsqu (2026-11-12):** on a MeshCore board the compact frame rides COBS-framed in a contact text DM (about 105 B of plaintext), retried by Knit's session; `AIRINGS`, the deadline and the payload cap become per-kind traits.

**Amended 2026-10-30 (below, "firmware 2.8 PKI-encrypts every compact DM"):** the DM is never kept off PKI by the Knit
secondary; it is sized and priced as a PKI packet, and ADR 2026-10.aajj builds Plan B.

**Superseded in part by ADR 2026-10.ug4a (2026-10-29):** the ✓✓'s pacing. It is a `FrameClass.DIRECT` frame now, shed before a DM or a reaction but dequeued in its turn, and it may spend a window's last quarter: ADR 054's tick class and tail are gone. Every airing is booked and refunded against the one ledger, with no bucket.

Supersedes: ADR 039's DM form (a DM rode the plane as its signed, ratchet-sealed mesh frame), ADR 2026-10.a4pm (the
reach gate and the probe), ADR 2026-09.5dt2's `RideGate.reachGated`, the DM parts of ADR 054 (the `FanoutHint.TICK`
class of a DM-form tick; the link and spool covers stay), and ADR 2026-10.rp3s's probe, first-hearing re-offer and
heard-loss repair. Amends ADR 2026-09.4n5p (the legacy-DM refusal is the text port's alone) and keeps rp3s's
re-probe, re-keyed.

**What was observed.** A 40-character DM rode LoRa as its signed, ratchet-sealed frame: about 244 B, two packets
broadcast at hop 3 to every board in range, and its ✓✓ another 221 B packet. Nothing on the air said whether it
arrived, so the plane carried a reach gate, a probe per window, a re-offer on first hearing, a heard-loss repair and
a persisted memory for each — the machinery ADR 2026-10.a4pm and 2026-10.rp3s built to guess, from frames the peer
happened to air, whether a DM had a chance. On the 2026-10-04 field walk the DM never landed.

**What changed.** A DM, its ✓✓ and a DM reaction leave as **one** compact packet, tag `0x11` (`LORA_DIRECT_TAG`,
registered in `FastFrameCodec`'s tag registry and `docs/WIRE_COMPAT.md`): `tag 1 | pairTag 4 | salt 8 | frameId 16 |
sentAt u48 6 | AES-256-GCM` around the v3 compact content, 51 B of overhead. It is a Meshtastic **unicast with
`want_ack`** (`MeshPacket` field 10) to the recipient's board, on the bound Knit **secondary** (never slot 0 — a direct
send is refused there, counted `loraDirectSlotZero`; the reason given here, that the firmware PKI-encrypts it on slot 0
only, was wrong: it does on every slot, see the 2026-10-30 amendment), `PRIVATE_APP`,
`hop_limit = HOP_LIMIT`. The firmware's retries and the destination's ACK replace the reach gate. The signed copy still
goes to custody, the spool and the links exactly as before; LoRa no longer carries it, and `LoraFramePolicy.eligible`
admits only an own one-packet room post. Old builds drop `0x11` as `UNKNOWN_TAG`.

The board seam became board-neutral at the minimum a MeshCore board needs: `MeshtasticLink.send` takes a
`LinkDestination` (`Broadcast | Direct(BoardAddr, ack)`, `BoardAddr` an opaque value class over today's node number,
so it can hold MeshCore's key prefix later), returns its handle in `SendResult.Queued.id`, and reports
`PacketOutcome.Acked(byDestination) | Unreachable | Refused(reason, byDestination) | NoOutcome` on `outcomes`.
`MeshtasticSession` keeps the destination of each acked send (bounded, cleared on `stop`) and tells a destination's
ACK from an implicit one; `MAX_RETRANSMIT` / `NO_RESPONSE` are `Unreachable`; a `Routing` `NONE` about a broadcast is
no outcome, so `loraNak` and the `lora nak` log no longer count `NONE`. The DM auto-reply is the one direct send
without `want_ack`.

The transport (`LoraMeshTransport`, a `LoraDirectSink`) seals and sends behind four seams it defines in
`mesh/lora/LoraDirect.kt` — `LoraDirectCrypto` (seal, open), `LoraDirectInbox` (deliver), `LoraDirectSource` (our
unacked DMs as plaintext) and the board map (`Flow<Map<String, LoraBoardHolder>>`, pinned contacts with `loraNode`,
the capability, and a profile version). Every decision is in a pure policy: `LoraDirectPolicy` (reach marks, the
in-flight table and its deadlines, the parked offers) and `LoraReprobe`.

- **Gates**, asked at offer and again before the first byte (`RideGate.direct` / `reachHeld` / `unackedFrameId`,
  `StaleAtSend.NOT_DIRECT` / `HELD` / `ACKED` / `SLOT_ZERO`): DMs switched on; the peer in the board map with the
  capability, at the same board; no live link and no spool cover; the bound slot not 0; one copy per frame id queued
  or awaiting its answer (`hasQueued` and the in-flight table — Stage 3 must keep this); the peer not marked
  unreachable or refused; one send in flight per peer not known reachable (the rest parked, replayed on an ack,
  dropped to the source on a failure); and the seal fitting one packet at `maxPayload` less `want_ack`'s two bytes in
  the `ToRadio` (`loraDirectTooLong` otherwise).
- **Reach is a radio's, never a person's.** `Reachable` after the destination's own ACK, lingering 45 min;
  `Unreachable` after `MAX_RETRANSMIT` or no outcome by the deadline (never `Reachable` on silence); `Refused` when the
  destination's board refuses what reached it, held until their profile changes — hearing them does not lift it. An
  implicit ACK is counted (`loraDirectImplicitAck`) and ends nothing. The author-keyed `reachable` set is fed by a
  fresh authenticated compact DM *from* the peer, never by an ACK. After a restart every board is `Unknown`.
- **Every send ends.** It carries a deadline of `AIRINGS` gaps at the firmware's busiest contention window plus 10 s
  (`LoraDirectPolicy.deadlineMs`, about 2 min for a full packet at LongFast), so the firmware's own answer always
  comes first; past it, `NoOutcome`. The table is bounded (32) and cleared when the board goes. A send whose
  `queueStatus` never came back (`SendResult.Timeout(id)`) is awaited under the handle the session gave it, not
  abandoned. A send that ended unanswered is remembered (bounded) so a destination's ack replayed late from the board's
  to-phone queue still marks the board reachable, booking nothing more. A relay's implicit ack stops the firmware's
  retries (`ReliableRouter::perhapsGenerateImplicitAckForOwnOverheard`), so the field's usual failure is an implicit
  ack, then silence, then `NoOutcome`.
- **The hearing hook.** A packet clears an `Unreachable` mark only if it comes from a board in the map, carries an
  RSSI, did not come off MQTT, is not our own board, and its `rx_time` (`MeshPacket` field 7, now decoded) is within
  3 min when present — which filters the handshake's NodeDB replay and the to-phone queue replayed at reconnect. Any
  portnum counts, slot 0 included; the session now surfaces NODEINFO and a far board's ROUTING packets for it. The
  edge out of `Unreachable` resends the newest unacked DM only once the current gap has passed since the failure, and
  flushes the older ≤ 2 only after its destination acks it; each resend re-asks `isUnacked` at send, never behind a
  timer. A hearing of a received compact DM is noted only after `inbox.deliver` returns, so a ✓✓ it carried is
  applied first.
- **The re-probe keys on our DMs with no ✓✓, whatever the radio said** (`LoraReprobe`, rp3s's schedule, persisted
  under its old `ReprobeStamp` keys): 15 min after the first, doubling to 4 h. A destination's ack of a fresh DM resets
  the gap and asks again one base gap on (the phone may be away from the board); an ack of a re-aired one keeps the gap
  it has earned, so a board that acks everything while its phone stays away is asked at 15, 30, 60 min and on, never
  pinned at 15. A hearing pulls the round forward but never resets it; a ✓✓ on the last re-aired DM resets it. A
  restored schedule for a peer without the capability is forgotten on its first due round; with no board map yet it
  only defers. A refusal lapses to unknown after the re-probe's cap (4 h), so a board set up again without a profile
  edit is asked once more.
- **Air.** A compact packet is priced unsigned (`LoraAirtime.UNSIGNED`: 2.8 signs broadcasts only), admitted against
  `AIRINGS` (5) and **booked for all five at send**, so a send still in flight holds its retries against the next
  frame's admission; a destination's ack (or refusal) refunds the airings that had not flown, counted at the quietest
  band's gap so the refund errs small (`LoraAirtime.refund`). A give-up, silence or a lost board keeps all five. Our
  board's ACK of every compact DM addressed to us — opened or not — is booked as a nominal 8 B. The ✓✓ is
  `FrameClass.TICK`, so it never spends the last quarter of a window. `RETRANSMITS = 4`: firmware 2.8 makes
  `NUM_RELIABLE_UNICAST_ATTEMPTS = 5` attempts (`NextHopRouter.h:115`, v2.8.0 / v2.8.1), 2.7.26 made three, so a 2.7
  board is over-booked — the conservative error. The gap is `getRetransmissionMsec`'s (`RadioInterface.cpp:813-826`):
  `2·air + (2^CW + 2·CWmax + 2^((CWmax+CWmin)/2))·slot + 4.5 s`, `CWmin = 3`, `CWmax = 8`, the slot ≈ 44.5 ms at
  LongFast (`LoraAirtime.slotTimeMs`). The board trial measures the count.
- **Receive.** A `PRIVATE_APP` packet starting `0x11` is taken before the bound-channel filter, on the bound slot or
  index 0, only when addressed to our board, and whatever our own DM switch says (our board already acked it). The
  opener names the sender; a stranger, a failed seal and an out-of-window stamp are each counted and dropped.
- **Composer.** `LoraSizeHint.DM_BODY_BYTES` is 160 B: body plus the inline acks `inlineAcksFor` may spend out of it, in
  one packet at 228 (175 B of plaintext), measured with incompressible text in `CoordinationPlaneSizeBudgetTest`. A
  reply or an attachment leaves no room; the hint now names all three.

**What it costs.** At LongFast a 40-character DM is one 95-B packet, 1.13 s, and its ✓✓ one ~76-B packet, 1.0 s — 2.1 s
for the exchange against about 5 s before (two packets for the DM, one 221-B packet for its ✓✓) — plus the far board's ~0.5 s ACK each way. The worst case is five airings: 5.7 s for that DM, 10.6 s for a full 226-B one (a give-up about 46 s / 56 s after the send on a quiet band). A burst to a board that is off costs one send and its retries, not one
per DM. The plane no longer persists the probe window or the re-offer's hour (`dmProbes` / `reoffered`; an older blob
still loads).

**What it does not cover, and the traps.**

- *A destination's ACK says its radio took the packet.* Never read it as delivery to the phone or as presence; the
  re-probe exists because of that.
- *Mixed fleets.* A Stage-1 author gets no ✓✓ over LoRa from a Stage-2 recipient (the recipient's ✓✓ rides compact,
  which the author's build drops), and a Stage-2 author sends nothing compact to a peer whose profile lacks the
  capability. The capability is learned only through the signed profile.
- *Privacy.* `from`/`to` node numbers are cleartext on the air, and the static per-direction pairTag links packets.
- *Content ctls* (resets, seeds, intro `CTL_PROFILE`, scope config, transfer, call) no longer ride LoRa at all.
- *The want_ack ToRadio.* `PACKET_OVERHEAD` (24) never counted the stated `hop_limit`'s two bytes, so a full broadcast's
  write at MTU 255 is already two bytes past one ATT write (Android splits it as a long write). The direct cap takes
  `want_ack`'s two bytes off its own payload so it is no longer than a broadcast's; a full one is still that long.
- *Plan B, not built:* a PKI unicast on slot 0 (+12 B), the destination's key injected with `add_contact`, if a board
  trial shows a secondary-channel unicast is refused or not acked on some firmware. (Built 2026-10-30 as ADR
  2026-10.aajj: every compact DM is already a PKI unicast, and the key is taught on our own board's refusal.)

Tests: `LoraDirectPolicyTest`, `LoraDirectTransportTest` (over `FakeMeshtasticAir`, which now models a unicast reaching
only its destination, the board's ACK whatever the phone does, every retry as an airing, `MAX_RETRANSMIT` in real
seconds, implicit acks, a lost ACK, no outcome, asymmetric links, the replays and a Knit channel at another index),
`LoraReprobeTest`, `MeshtasticSessionTest` (the routing), `MeshtasticProtoTest` (the `want_ack` and `rx_time` vectors),
`CoordinationPlaneSizeBudgetTest.aDmAtTheHintBudgetIsOneCompactPacketAtTheMtuFloor`. Board trial owed on 2.8 before
release: (0) a `PRIVATE_APP` unicast on the Knit secondary arrives un-PKI'd and its destination acks it; (b) far board
off → `MAX_RETRANSMIT` → unreachable → cleared on hearing → delivered; (c) one packet per DM measured; and the retry
count read off the air.

## The crypto half

Drafted by Stage 2b (2026-10-29), proposed with the rest.

**The seal** (`mesh/crypto/LoraDirectSeal`, the `LoraDirectCrypto` the transport is handed). The key is the static
identity agreement `X25519(our identity key, their identity key)` — the pair secret the spool's pair scopes use
(`ScopeCrypto.pairSecret`). Every derivation is HKDF-SHA256 over it with a 32-byte zero salt and `info = label ‖
senderId ‖ recipientId`, the node ids as their 16 canonical bytes (#178): `knit/lora/v1/key` (32, the AES-256-GCM key
`kDir`), `knit/lora/v1/nonce` (32, a separate nonce key — `kDir` is never fed back in as IKM) and `knit/lora/v1/tag`
(4, the pairTag). All three are directional, so B→A differs from A→B and a reflected packet finds no tag. The nonce is
`HKDF(kNonce, frameId ‖ salt)[0..12]` with an 8-byte salt drawn fresh per seal, so a resend of one frame never reuses a
nonce. The AAD is the 35 header bytes and both node ids, sender first. `docs/SPOOL_PROTOCOL.md` C-3.5-5 is amended: the
pair secret keys the `knit/lora/v1/…` family too, every derivation labelled, and the identity DH key now authenticates
traffic as well as naming scopes. Known answers: `vectors/lora-direct-v1.json` (`LoraDirectVectorTest`); refusals:
`LoraDirectSealTest`. No forward secrecy on this leg (the maintainer's call): the ratchet still seals the signed copy.

**The trust boundary.** The compact door is never a `WireEnvelope`: nothing about it is verified, custodied, relayed
or deduped as a frame, so ADR 059's "one unsigned `WireEnvelope` shape" stands. The sender is never read off the
packet: the pairTag picks candidates out of an index over pinned peers — never ourselves (45763fb6) — and only a
candidate whose key authenticates the AEAD names the sender; colliding tags are all tried. The AEAD opens before any
branch acts. A `sentAt` older than custody's TTL (24 h) or more than `MAX_FUTURE_SKEW_MS` ahead of our own clock is
refused at open (`ClockRefused`, `loraDirectClockRefused`), which bounds a captured packet's replay. No failure on this
door — stranger, auth, clock, refused shape — ever feeds the ratchet's reset heuristic. The index is rebuilt off the
peer table only while the LoRa plane is switched on (`MeshManager.watchLoraPairs`), re-deriving only a changed key; a
peer pinned a moment ago is learned at offer time (`LoraDirectSeal.learn`). A key X25519 refuses is left out.

**KCI and deniability.** A static-static key means whoever steals one identity's DH key can forge compact DMs *to* that
identity from any of its contacts (key-compromise impersonation) and read every past and future compact DM of that
identity's pairs. Both parties hold the key, so a compact DM proves nothing to a third party (deniable), where the signed
copy's Ed25519 signature does. Accepted for one radio packet; the signed copy is unchanged.

**The capability.** `Protocol.CAP_LORA_DIRECT = 0x10000`, Android-only for now (`docs/WIRE_COMPAT.md`). Our profile
carries it only while the plane **and** its DM switch are on and the build is bound to read `0x11`
(`MeshManager.bindLoraDirect`); of the two options the 2a review left open we picked this one, not "let the ✓✓ ride
compact whatever the switch says": a peer with DMs off would otherwise draw compact DMs its board acks and never answer
compact, and the sender's re-probe would ask for ever. Our profile names its board (`loraNode`) only while the plane is
on. The bit is learned only through the signed cleartext profile — the sealed `CTL_PROFILE` never carries
capabilities — so a pinned pair that upgrades while only LoRa joins them learns it late, and one that downgrades keeps a
stale bit until its next profile reaches us; a stale bit costs a packet the far app drops, nothing more. The board map
(`MeshManager.loraBoardMap`) holds pinned peers naming a board; the ranking for a board two profiles name is the
amendment's below.

**Delivery** (`InboundPipeline.deliverLoraDirect`, the `LoraDirectInbox`). The plaintext decodes with the v3 compact
schema and must be supported; exactly three shapes are taken — a message, `CTL_RECEIPT`, `CTL_REACTION` — and any
`gk`/`sc`/`pr`/`xf`/`cl` payload or other `ctl` is dropped as `LORA_DIRECT_REFUSED`. A blocked sender gets nothing, not
even a ✓✓. The local `RelayEnvelope` takes the sender from the index and the recipient as us, and is never originated.
A receipt runs `applySealedReceipt` per id inside one write transaction, with no ratchet mutex: its
`recipientOf(ackId) == sender` guard holds unchanged, the sender being the authenticated pair peer (Q3). A reaction runs
`applySealedReaction` the same way, `noticeReaction` after the commit. A message goes through `deliverChat` —
moderation, the quote judge, the notification, the attachment's pull — with a persist that writes the row, its
`lora_direct_seen` mark and its inline acks in one transaction, then the ✓✓ through `acknowledge` on `DeliveryPlane.LoRa`
(the coalescer). Deliveries are serialised (`loraDirectLock`, never taken inside a transaction).

**The ratchet when the compact copy wins (Q1): the signed copy still runs its ratchet step.** The `lora_direct_seen`
table (DB v28; `frameId, peerId, arrivedAt, ratchetDone`; not backed up, ratchet state) is checked in
`decryptAndDeliver` *before* the exists-gate. A marked v2/v3 copy from the marking sender whose step has not run opens
through the same lock-free peek and committed re-open as `decryptAndDeliverV2`, and the commit writes only
`ratchetDone` and the inline acks the compact copy may have shed — no row, no moderation, no notification — then
`onPeerFrameOpened` runs (pz9g). A step already run, or a v1 copy, is acked as the gate acks. So the ratchet sees exactly
the sequence it would with no LoRa leg: no skipped-key residue for the delivered index, an X3DH init carried only by a
LoRa-delivered opening run is processed when its signed copy lands (the both-initiate race then resolves as ever), and
confirmation and the `pairwiseRoot` export stay on schedule. A ratchet-only open that fails is counted
`LORA_DIRECT_RATCHET_MISSED` and never feeds `onRatchetFailure`. Rejected alternatives: leaving the exists-gate as it was
(a skipped key per compact DM and, for a LoRa-only opening run, an unprocessed init), and opening the signed copy into
the row (a second write and notification). A signed copy that lands first toward a peer claiming the door is marked
with `ratchetDone` true; one that lands while its compact copy is being written keeps the compact row. The exists-gate's
re-ack stays (a compact copy after its signed copy is acked again): it is the compact ✓✓'s only retry.

**Deleted messages stay deleted (Q2).** The signed path's tombstone today is the ratchet's consumed key: a re-served
signed copy of a deleted DM fails as a duplicate. The compact path has no ratchet, so it refuses (and acks) any frame id
`lora_direct_seen` holds whether or not the row exists, and `LocalMessageDelete` never touches the table. Rows are swept
48 h after `arrivedAt` on our own clock, outlasting the 24 h compact window and the spool's 48 h. Receipts and reactions
keep no mark: both are idempotent or last-writer-wins.

**The offers** (`MeshManager.offerLoraDirect`). Beside `originateSigned`, never instead: `sendChat` (DM arm,
`DirectKind.MESSAGE`), the DM branch of `sendReaction` (`REACTION`), `originateDeliveryTick` and `sealDmReceipt` on the
LoRa plane (`RECEIPT`), and `flushPendingFor` for a DM that waited on its key. The content is `row.sealedContent()`
through the v3 layout — the signed copy's own, id and stamp included — with the inline acks the signed copy carried; it
sheds them when that is what fits one packet at the MTU floor (`LORA_DIRECT_PLAINTEXT_BYTES`, 175 B). A content with no
canonical compact form has no compact copy; one still too long is the plane's `loraDirectTooLong`. Only toward a pinned
profile carrying the bit, and only while `sentAt` is inside `LORA_DIRECT_SEND_WINDOW_MS` (the receiver's 24 h less an
hour). `LoraDirectSource` returns our unacked DMs inside the same window that fit one packet, newest first, with no
inline acks, asking the database at every call. A reset's re-seal offers nothing compact: it repairs the ratchet, which
the compact leg never rode. The coalesced ✓✓ leaves as compact ticks of at most `LORA_DIRECT_TICK_ACKS` (10) ids,
riders included — exactly 175 B, pinned by `CoordinationPlaneSizeBudgetTest.aCompactTickAtItsCapIsOnePacketAtTheMtuFloor`
— the first under the signed tick's id; the signed tick keeps `MAX_LORA_TICK_ACKS` (12).

**What leaves LoRa.** `MeshTransport.longRangeFanout`, `FanoutHint`, `FrameFanout.shouldLongRangeFanout`, the
`chatHint`/`hint` arguments, `FarPeerFrameSource`/`framesFor` and the composite's dispatch are deleted; `InboundPipeline`
no longer re-fans a DM-form frame. Every content ctl — resets, seeds and key replies, intro `CTL_PROFILE`, scope config,
transfer, call — travels custody, the spool and the links only. For a pair joined by LoRa alone that costs presentation
(no sealed profile update, no group keys) and the signed copies, so custody converges only when they meet by a link or
a relay.

**Air with real sizes.** A 40-character DM's compact plaintext is 44 B, its packet 95 B (≈ 1.13 s at LongFast); a ✓✓ of
one id is 21 B of plaintext, 72 B on the air (≈ 1.0 s), ten ids 175 B / 226 B; plus the far board's ≈ 8-B ACK each way.

**Residue.** Two copies of one DM landing within the same instant on the signed and compact paths can notify twice (the
row is single). A burst past one in flight and eight parked crosses the rest only on the re-probe or a link. The iOS
port neither sets the bit nor reads `0x11`.

Tests: `LoraDirectSealTest`, `LoraDirectVectorTest`, `InboundPipelineTest`'s compact-door cases, `MeshManagerTest`'s
compact-copy cases, `KnitDatabaseMigrationTest` (26 → 27), `CoordinationPlaneSizeBudgetTest`, and `LoraDirectLabTest`
(scenarios a–i), with `RoomTickPlanesLabTest`'s DM cases rewritten to end on a link. `MeshLab` binds every board node's
seams; `KNIT_LAB_BOARDS=1` gives every node a board, the sweep that ran `SessionLabTest`,
`CustodyLabTest.bothSidesSendWhileApartAndMerge` and `RestoreLabTest` with compact DMs in play.

### Amendment (2026-10-29, Stage 2b review): answers never start a session

`RestoreLabTest` under `KNIT_LAB_BOARDS=1` split a pair on two roots, both responders. A compact copy lands a DM's row
before its signed copy reaches the ratchet, so the ✓✓ (and a reaction) for it was sealed before the reader held the
author's session: as a fresh X3DH init with no session, or on the reader's own still-unanswered init. Every LoRa first
contact became a both-initiate race, and a race leaves ctls carrying the loser's init in custody. Re-served to a node that
has since restored and sent its flagged reset, such a frame wins `RatchetEngine.resolveRace` (no `prevRoot` after a wipe)
and the restored node adopts the dead era (crypto-reviewer's trace; seeds 2000, 2004).

- **The ctl-seal gate.** `RatchetSessions.sealAnswer` (and `sealCtl`) decides under the session lock: with no session,
  or only our own init unanswered, it returns `AnswerSeal.Declined` and persists nothing. It gates the coalesced DM ✓✓
  (`MeshManager.originateDeliveryTick` from `flushDmAcks`), `InboundPipeline.sealDmReceipt` on the LoRa plane and the
  re-ack of a marked signed copy (`loraDirectCopyTaken`), and `MeshManager.sealDmReaction`. A decline never falls back to
  a cleartext receipt or reaction (ADR 018): the ✓✓ goes as its compact ticks alone under a fresh frame id, the signed ✓✓
  is the re-ack the signed copy draws once its ratchet-only open lands; a ✓✓ declined there too (our own reset or init
  still unanswered) is held by id (`MeshManager.holdDeclinedTicks`, ≤ 64 per author) and sealed as one answer, with no
  compact copy, once the session's root moves or on a heal. A declined reaction airs compact and is held the same way
  (`HeldReactions`, newest per message). Both holds are in memory; a process death loses only the signed copy. A ✓✓
  sealed by any path drops its ids from the hold, so none is sealed twice. With no session the gate declines even when
  the ratchet-capable author's prekey will not decode — a cleartext receipt there would purge the DM's signed copy from
  every carrier before its ratchet step ran; only an author without the ratchet bit keeps the legacy receipt.
- **The compact ✓✓ carries the DM ids alone.** Room ticks riding the signed tick never air (rp3s).
- **The compact ✓✓ is the DM path's only.** `originateDeliveryTick` offers compact ticks only from `flushDmAcks`;
  `AckSync`'s group and commons escalations never reach `offerLoraTicks` (a room or group ✓✓ never airs, rp3s).
- **Every signed-first DM from a pinned peer is marked** in `lora_direct_seen`, whatever capability we hold for them: a
  stale profile must not let a re-aired compact copy resurrect a deleted row.
- **The board map's ranking.** A board two profiles claim goes to a contact — verified, an accepted conversation, or a
  DM we wrote in — before a stranger, and to the newer claim only within a rank; our own board is never anyone's, and a
  compact packet from our own board is ignored.

- **A re-delivery's re-seal is an answer too, bounded per era (meets ADR 2026-10.8hn6).** Drafted at the rebase onto
  main's 8hn6 (2026-10-29). Every signed-first v2 DM from a pinned peer is marked, so a re-served signed copy lands in
  `loraDirectCopyTaken`, not at the exists-gate: both call `acknowledge` with `reDelivery`, so 8hn6's ledger bounds both
  doors, and every re-delivery seals as an answer (`sealAnswer`): never a fresh init, and never under our own unanswered
  reset — re-rooted, marked or a restore's, any session with a reset stamp (`lastResetSentAt > 0`). Such a re-delivery
  is declined and held like any other answer, where 8hn6 alone re-sealed under our reset at once; its one receipt in the
  new era is sealed when the hold flushes (the root moves or a heal), or by the next re-delivery once the author
  answered. The exists-gate's unmarked re-delivery (a v1 copy, or a row from before the marks) may ride our own
  unanswered init with no reset stamp (`rideOwnFirstContact`): usually the one our first receipt minted for a v1 first
  contact, which the author already holds in custody, and declining there switched off 8hn6's rule 5 re-arm for a
  receipt the author custodied but never applied. The flag rides any such init, a race-kept winner's included (a v1
  first contact, then both sides initiate and we win, then a re-serve past the floor): nothing on the row tells the two
  apart, so the code is not narrowed, and the case is #189's (below). A marked copy's re-ack never rides our init: there it
  would be a race's winner, whose answers re-served to a restored loser are #189. `AnswerSeal.Sealed` carries the root
  tag its seal committed under, and `sealDmReceipt` files exactly that. A decline files nothing in the ledger, so a held
  ✓✓ can never be skipped as already answered; and a skip touches no hold. A held ✓✓ flushed by
  `MeshManager.flushHeldTicks` is the coalescer's batch shape and records nothing either (8hn6: "neither are the LoRa
  coalescer's batch"), so a later re-delivery off the board costs at most one more receipt, recorded then. Residue: a
  re-delivery with no session at all (a session forgotten since) is declined and waits for one, where 8hn6 started a
  fresh init; the hold is in memory, so a process death loses it and only the next re-delivery holds it again; and under
  our own reset a receipt the author custodied but never applied waits for the reset's answer. This rule rests on the
  answer gate, so it is Android's until a port has one; 8hn6's rule stands for a port without it. Regression:
  `InboundPipelineTest`'s `aReServedDmUnderOurOwnUnansweredResetIsHeldNeitherSealedNorSkipped`,
  `aReServedDmAfterAResetDrawsExactlyOneReceiptInTheNewEra` (now the author's adopted reset) and
  `aV1FirstContactsReceiptIsReSealedPastItsFloorUnderItsOwnInitButNeverUnderOurReset`;
  `RatchetSessionsSealTest.aReDeliverysAnswerRidesOurOwnFirstContactInitButNeverOurReset`; `SessionLabTest`'s
  `aRestoredRecipientHoldsABackFilledDmsReAckUntilItsResetIsAnswered` and
  `aRestoredRecipientThatRestartsBeforeTheAnswerHoldsTheNextBackFillsReAck`.

The residue is #189 (ADR 2026-10.j67x's "not covered", #184 its sibling). It has a second door since the rebase onto
8hn6: an unmarked exists-gate re-ack past its floor rides a race-kept winner's init (`rideOwnFirstContact`, the bullet
above), extending the strand by at most one receipt's custody life, and #189's fix must cover that door too. The
first door: the race winner's answer to the loser's init (`IntroSync.onPeerFrameOpened` → `sendIntroTo` → `sealDm`
under the unconfirmed winning session) still carries the winner's init, and re-served to a restored loser it wins `resolveRace` against the restored node's flagged reset.
`LoraDirectLabTest.aLoraFirstContactLeavesNoInitInAnyTickAndSurvivesARestore` shows it and is held under #189; it needs
only a both-initiate race and a restore inside custody's window, without LoRa.

### Amendment (2026-10-29, ADR 2026-10.4mjm): both #189 doors close at the loser

Rule C closes the #189 residue above, and it closes it at the restored loser, not at either door. The winner's intro
answer and the exists-gate re-ack riding its init (`rideOwnFirstContact`) still carry its init, and either can still
win `resolveRace` against the restored node's unanswered reset; the loser now flags that reset as its own init lost to
a race, and the winner's answer under the reset, sealed past the skew bound after the winning init, moves it back. The
swap does not depend on which door delivered the init. `LoraDirectLabTest.aLoraFirstContactLeavesNoInitInAnyTickAndSurvivesARestore`
runs again: it forces the intro ahead of the answer, requires the swap counted (`ratchetSwappedBack`), and narrows its
custody oracle to ✓✓s and reactions, the gate's claim (`LabNode.initBearingAnswersFrom`). Regressions:
`RatchetSessionsReclaimTest.theSecondDoorAReAckRidingTheWinnersInitIsReclaimedPastToo`, and
`RestoreLabTest.aRestoredRaceLoserWhoMeetsTheWinnersOldInitFirstMovesBackOntoItsReset` (board-less).

### Amendment (2026-10-29): our board's ACK is booked only when the firmware sends one

- **2026-10-29 (`want_ack` decode):** Our board's ACK is booked only when the firmware sent one, replacing "Our board's ACK of every compact DM addressed to us — opened or not — is booked as a nominal 8 B" in **Air**.
  - **Decode:** `MeshtasticProto` now decodes `MeshPacket.want_ack` (field 10) and `next_hop` (field 18) onto `ReceivedPacket` (`wantAck`, `hopLimit`, `nextHop`).
  - **Booking:** `LoraDirectPolicy.boardAcks` books the nominal 8 B for a compact DM addressed to us, opened or not, in two cases:
    - it asked for `want_ack`;
    - its sender's next-hop routing named our board (`next_hop` = our node number's last byte) with hops left.
  - **Firmware** 332b5b0a2, `ReliableRouter::sniffReceived` (`ReliableRouter.cpp:123-158`):
    - a decoded `want_ack` unicast to us with no `request_id` or `reply_id` is ACKed (137-139);
    - without `want_ack`, only the `next_hop` case draws a hop-zero ACK (156);
    - a unicast with neither draws none;
    - a duplicate the board re-ACKs without handing it to the phone (`NextHopRouter.cpp:163-170`) stays unbooked.
  - **Effect:** every compact DM a Knit build sends asks for `want_ack`, so between Knit builds the booking is unchanged. What stops is booking a foreign or forged `0x11` unicast that asked for no ACK.
  - **Guards:**
    - `MeshtasticProtoTest`: field 10 set, absent and false; field 18.
    - `LoraDirectPolicyTest.ourBoardAcksAUnicastThatAskedOrThatNamedUsItsNextHopWithHopsLeft`.
    - `LoraDirectTransportTest.ourBoardsAckIsBookedForEveryCompactDmAddressedToUsThatAskedForOneOpenedOrNot` and `aCompactDmThatAskedForNoAckBooksNothing`.

### Amendment (2026-10-30): firmware 2.8 PKI-encrypts every compact DM

Found 2026-10-29 by the lora-reviewer reading firmware 2.8.0 and 2.8.1, confirmed at `v2.8.1.8e6a88d`. Builds on, and
partly supersedes, "What changed" (the secondary keeping the DM off PKI), "Air" (the unsigned price, the 8-B ACK) and the
trial step (0).

- **Every compact DM is a PKI unicast.** `Router::wouldEncryptWithPKC` (`Router.cpp:1189-1212`; `:1163` at
  `v2.8.0.47db0e3`) never reads the channel index: it excludes only channels named `serial`/`gpio`, broadcasts, a
  licensed owner and the TRACEROUTE, NODEINFO, ROUTING and POSITION ports. So our `0x11` `PRIVATE_APP` unicast on the
  Knit secondary is PKI-encrypted, and the firmware never falls back to the channel key: with no key for the
  destination our own board refuses it (`PKI_SEND_FAIL_PUBLIC_KEY`, 39, `Router.cpp:1347-1355`) and nothing airs. That
  path, the `add_contact` that answers it and the destination's `PKI_UNKNOWN_PUBKEY` (35) are ADR 2026-10.aajj.
- **Sized for PKI, always.** The firmware refuses an encoded `Data` past 227 B under PKI (`Router.cpp:1349`), so one
  packet carries at most `MeshtasticProto.MAX_PAYLOAD` less `PKC_OVERHEAD_BYTES` (12): 219 B, against the 226–229 B the
  `want_ack` write allowed, which made a seal of 220–229 B a `TOO_LARGE` from our own board that never flew. The two
  limits do not stack (`want_ack` bounds the BLE write, PKI the firmware): one pure cap, `LoraDirectPolicy.payloadCap`
  = `min(MAX_PAYLOAD − 12, maxPayload − WANT_ACK_FIELD_BYTES)`, read by the transport's offer and by
  `MeshManager.LORA_DIRECT_PLAINTEXT_BYTES` (168 B, was 175). `LORA_DIRECT_TICK_ACKS` is 9 (ten ids are 175 B), pinned
  by `CoordinationPlaneSizeBudgetTest.aCompactTickAtItsCapIsOnePacketAtTheMtuFloor`; a ten-id tick would have been
  refused as too long and its DM re-probed every 4 h. `LoraSizeHint.DM_BODY_BYTES` stays 160: re-measured with `-i`, a
  160-B body is 164 B of plaintext, so the 12 B came out of the old margin (11 B → 4 B). The overhead is reserved
  always, never learned: every compact DM that flies on 2.8 is PKI. A board in ham mode is the exception — no PKI, the
  unicast channel-encrypted and signed by the firmware's rule (2.8.1 when it fits, `Router.cpp:1270`; 2.8.2 only under
  `BALANCED`/`STRICT`) — and is priced so off the board's own snapshot (`LoraAirtime.price`), never refused at setup.
- **Priced for PKI.** `OutboundFrame.price` (`LoraAirtime.price`, ADR 2026-09.mhs5's 2026-10-30 amendment) adds the 12 B
  to a compact DM at all three places that price one: the pacer's admission, `onTaken`'s booking of every airing, and
  `launchFlight`'s `airMs`, which sets the refund, the retransmit gap and the deadline — one price read once per send. One constant (`MeshtasticProto.PKC_OVERHEAD_BYTES`), shared with the auto-reply.
- **The ACK carries a proof, on index 0.** A 2.8.1 board that holds the sender's key — and one that decrypted a PKI DM
  does — appends `Routing.ack_proof` (`AckProof.cpp:133-146`, `ACK_PROOF_SIZE` 8, `CryptoEngine.h:31`): the receiver
  books `ACK_PAYLOAD_BYTES` = 8 + 10. The PKI DM is reported on the receiver's index 0, so its ACK goes channel-keyed on
  the receiver's primary (`ROUTING_APP` is never PKI'd). Two boards whose primaries share a name but not a PSK decode
  the DM and never the ACK: `MAX_RETRANSMIT`, the board marked unreachable, the DM delivered all the same — the
  re-probe's ✓✓ is what settles it.
- **Received on index 0.** A 2.8 board reports every compact DM PKI-decrypted on index 0 with `pki_encrypted`
  (`MeshPacket` field 17, now decoded onto `ReceivedPacket.pkiEncrypted`, read by nothing that decides); `onDirectPacket`
  already took index 0. Its radio now counts in `boardsHeard` too, but only once the seal opened (index 0 is the public
  slot; a stranger's packet there counts nobody).
- **The "refused" path narrows.** A Restored board still holds keys, decodes the PKI DM on index 0 and acks it, so
  `NO_CHANNEL` → `REFUSED` fires only from a board with no keys at all. `PKI_UNKNOWN_PUBKEY` from the destination is
  never `REFUSED` (ADR 2026-10.aajj).
- **The trial step (0) was wrong.** "A `PRIVATE_APP` unicast on the Knit secondary arrives un-PKI'd" is replaced by:
  (a) two 2.8.1 boards that know each other's keys — a maximum-length compact DM (219 B) and a 9-id ✓✓ arrive
  `pki_encrypted` on index 0 (`meshtastic --listen`), no `TOO_LARGE`, acked `byDestination`; (b) the receiver removed
  from the sender's board — a 39, counted, never silent (with ADR 2026-10.aajj: answered by an `add_contact`); (c) the
  sender removed from the receiver's board — a 35, our NodeInfo on the air, the DM delivered within a minute.

Regressions: `LoraDirectPolicyTest.theCompactCapIsTheFirmwaresPkiCheckUnderTheWantAckWrite` and
`anAckIsBookedWithItsProof`, `LoraPacePolicyTest.aUnicastIsPricedUnsignedAndABroadcastAtItsPortsCliff`,
`LoraDirectTransportTest.aSealPastThePkiCapIsRefusedAtTheOfferAndOneAtItFlies`,
`aDmIsPricedUnsignedAndTheReceiverBooksItsBoardsAck` and `aPkiDmOnIndexZeroIsDeliveredAndItsRadioCountsOnceItOpens`,
`MeshtasticProtoTest.aPacketsPkiEncryptedFlagDecodesAndAbsentIsFalse`, and `CoordinationPlaneSizeBudgetTest`'s two
compact-DM budgets. Not covered: decoding `MeshPacket.ack_proof_status` (field 23, so an `INVALID` proof never marks a
board reachable), a user turning on `use_aead` for the Knit secondary (invisible to Knit; peers without AEAD cannot
decode), and more implicit ACKs with three or more boards now that `LOCAL_ONLY` boards relay opaque PKI unicasts
(`20f7ab1be`).

### Amendment (2026-11-01, #261, draft): the signed copy's gate reads the row before the mark

The two copies of one DM are delivered on two coroutines, and the signed copy's pre-decrypt gate
(`InboundPipeline.alreadyDelivered`) takes no lock; the compact copy writes its mark and its row in one transaction. The
gate read the mark first, so a compact commit landing between its two reads showed no mark and a row: the signed copy
was acked unopened as an unmarked exists-gate re-delivery, and a first contact's init carried in it was never processed
(the recipient held no session, the author an unconfirmed init; nothing counted). The gate now reads the row first and
keeps the answer, then reads the mark, and only then takes the exists-gate on the kept answer. A row the compact copy
wrote implies its mark is visible to the read after it (a v1 row, a row from before the marks, or a non-pinned peer's
has none, and still takes the exists-gate); a mark seen with no row (a deleted message, or a compact copy's or a sibling
signed copy's commit between the reads) takes `loraDirectCopyTaken` as before; neither seen leaves the decrypt path, whose persist checks the compact row inside
its commit. Rejected: deciding on the row alone ("no row, decrypt"), which sends a deleted compact-delivered DM's signed
copy back through `deliverChat` (a second notification, Q2); taking `loraDirectLock` on the signed path (the LoRa
plane's lock on every signed DM); a read transaction around both reads (one more per signed DM, no gain over the order).
A side effect agrees with the 2026-10-29 amendment: a sibling signed copy that committed between the reads now lands in
`loraDirectCopyTaken` (no `rideOwnFirstContact`) instead of the unmarked exists-gate. Regression:
`InboundPipelineTest.aCompactCopyCommittingBeforeTheSignedCopysRowReadStillLetsItsInitThrough` (failed before the fix);
a mark with no row is `aDeletedCompactDmStaysDeletedWhenItsPacketReplaysOrItsSignedCopyLands`.

### Amendment (2026-11-04, #294, draft): stranded DMs catch up on a fact, never on the timer

**What was observed.** The Pixel 9 sent a DM 0.7 s before its relay sockets closed. The relay cover kept it off the
air, and nothing offered it to LoRa again: the only way back was the re-probe, one `BASE_MS` (15 min) out and pushed
back again by every newer DM its board acked (`onAcked(fresh = true)`), which then re-airs only the newest DM still
without its ✓✓. The resend after a hearing ran only on the edge out of `Unreachable`.

**What changed.** The hearing's tail is one function, `LoraMeshTransport.catchUp`, and four facts call it: a hearing on
the edge out of `Unreachable` (`heard`); a relay cover lapsing (`cover lapsed`, the peers that left the effective
cover) or lifted by a live compact frame (`lifted`, ADR 2026-09.y5f3's amendment of the same day); and the
destination's board acking a fresh DM (`after ack`, that DM skipped; never on a resend's ack, which carries its own
`flushAfter`). Each re-airs the newest of our unacked DMs and the older ≤ 2 after its ack, as the hearing did, with
two rules that keep it off ordinary chat and off a flapping relay:

- **Only a DM no board took.** `DirectDm.boardTook` is filled by `MeshManager.loraDirectSource` from
  `loraRadioReached`, every destination ack, a resend's included. A DM the board took waits on its phone, which is
  the re-probe's question, so two DMs to a present phone inside the coalescer's 45 s never re-air the first. The
  source drops the taken rows before its limit (`unackedTo(untakenOnly = true)`), so newer taken DMs never hide an
  older stranded one. The mark is in memory: after a restart the first catch-up per peer can re-air up to
  `RESEND_LIMIT` DMs a board took before the restart; their new acks then mark them and stop it. A DM with a copy
  queued or in flight is skipped too.
- **One backoff for every trigger.** Nothing goes inside the re-probe's gap since the last failure this process saw
  (`LoraReprobe.onHeard`, which pulls the round forward instead), and what goes is booked as a re-probe
  (`onReprobed`). Behind a fresh DM's ack it books at the base gap, since `onAcked` just reset it and a board that
  acked is no evidence the phone is away; otherwise a burst's acks doubled the gap to its 4 h cap within seconds (the
  lab's burst scenario caught it).

The log line keeps its prefix: `lora resend <id> -> <peer> (<why>, +<n> after its ack)`, or `lora catch-up refused
<peer>`. `LoraReprobe`, its persistence and `LoraPlaneState`'s keys are unchanged; no timer is added.

**Why this is not rp3s's first-hearing re-offer, which this ADR removed.** That re-offer re-aired a DM-form broadcast
on hearing any frame from its recipient, with no acks on the air to say what had arrived: a guess from airings, held
off only by a 2 s settle and an hourly bound per frame. A catch-up runs on a fact about the path (a board's ack, an
authenticated live frame from the peer, the relay itself dropping them) and re-airs only a DM that no destination
board acknowledged, so nothing the far radio already holds goes again.

**What it costs.** At most one DM's airings per trigger now, and two more after its ack: a 40-character DM is one
95-B packet (1.13 s at LongFast), five airings if its board stays silent. `after ack` and `lifted` are paced by what
the two users write; `cover lapsed` fires once per lapse; a relay flapping after a failure airs once per gap. A burst
past the parked limit now crosses the dropped DMs on the next acks rather than waiting for a link or the re-probe.
A ✓✓ is still never caught up: it is the coalescer's.

Tests: `LoraDirectTransportTest` (the catch-up section: each trigger, two DMs to a present phone, a board-taken DM, a
flapping relay, a resend's ack, the base gap behind an ack) and `RoomTickPlanesLabTest.dmsStrandedByARelayThatWentCatchUpOverTheAirAndTheFarSideAnswersThere`.
Device trial owed: the #294 recipe on two phones with boards; a 10-DM chat at under 45 s spacing with relays off keeps
`loraDirectResent` at 0; the far phone off with its board on, five DMs: resends stay within the re-probe's schedule.

### Amendment (2026-11-06, #300, draft): "sealed by any path" covers the coalescer's hold too

This section's rule, "A ✓✓ sealed by any path drops its ids from the hold, so none is sealed twice", was enforced for
`heldTicks` alone. `DmAckCoalescer` is a second hold, and nothing told it: a DM heard compact and signed inside the
45 s drew an instant receipt and then the flush's tick, so two signed ✓✓ for one id. Android only; the mechanism and its
costs are ADR 2026-10.8hn6's 2026-11-06 amendment, and three things change here.

- **The flush seals only what is unanswered.** `flushDmAcks` asks the 8hn6 rule by id and seals the rest. Every id keeps
  its compact tick, so an author who hears only the board keeps a prompt ✓✓: one offer under the signed tick's id, or
  under a fresh id when no signed tick goes. The exception is a seal that cannot be made: there each unanswered id takes
  the cleartext receipt and no compact tick, and only the answered ids air. With every id answered it does not call
  `originateDeliveryTick` at all, since an empty list would seal a tick of riders alone. Each skipped id counts on
  `reAcksSkipped=`.
- **The coalescer's tick and a held flush record.** This replaces the 2026-10-29 bullet's "`MeshManager.flushHeldTicks`
  is the coalescer's batch shape and records nothing either": both file the ids they sealed, so the later copy reads
  them as answered rather than costing one more receipt.
- **The hold's detached set is covered by a claim.** `flushHeldTicks` takes the set out of `heldTicks` before it seals,
  so `releaseHeldTicks` finds nothing from then on. `DmReAckLedger.claim`, taken before the read and the seal on all
  three paths, is what keeps a root change and the pipeline's own re-ack from both sealing the one id. The path that
  gives way holds the id, the claim's end flushes the hold, which settles it from the ledger, and an id goes back to
  the hold when its flush throws.

An id a reply carries inline (`DmAckCoalescer.take`) has no ledger entry, so its signed copy can still seal a receipt.
Regression: `DmTickOnceLabTest`.

### Amendment (2026-11-17, #343, draft): a re-probe carries the stranded backlog behind its ack

**What was observed.** In the MeshCore strand trial (P9 → P7, V4 boards on companion v1.18.0), DM1 went unreachable and
DM2 was held. P7's board was heard seven minutes after the failure, inside the gap, so nothing resent
(`LoraReprobe.onHeard` pulled the round forward instead). That round re-aired only DM2: `reprobeNewest` read one DM
and enqueued it with no `flushAfter`, and its board ack brought nothing behind it, since `after ack` runs only on a
fresh send. The round had doubled the gap to 30 min, and `onAcked(fresh = false)` kept it, so DM1 waited for the next
round, 30.5 min after DM2's board ack and 29.7 min after its ✓✓. The core is board-neutral, so Meshtastic does the same.

**What changed.** A re-probe carries the backlog the way a catch-up does. `reprobeNewest` still probes with the newest
DM without its ✓✓, whether a board took it or not, and that one DM is still the question the round asks. It now also
hands `enqueueResend` the older DMs no board took, read by catch-up's rule (`unackedTo(untakenOnly = true)`, minus the
probe and any DM with a copy waiting, at most `RESEND_LIMIT - 1`), as `flushAfter`. They air once the destination's
board acks the probe, in the same round. `flush` reads them again from the source and each asks
`LoraDirectSource.isUnacked` again at send, so a ✓✓ that landed meanwhile drops it. A DM a board took stays out: it
waits on its phone, which the probe is already asking. The log keeps its prefix: `lora reprobe <id> -> <peer>`, with
` (+<n> after its ack)` only when a backlog rides. `LoraReprobe`, its booking, persistence and `LoraPlaneState`'s keys
are unchanged.

**What it costs.** At most two more DMs' airings per round per peer, and only after a destination ack, booked like any
compact DM under the same ceiling. More than three stranded DMs still clear three a round. Each flushed resend's ack
moves the next round one earned gap on and never resets or doubles it, and an acked DM is board-taken from then on, so
it leaves every later backlog. `DirectDm.boardTook` is in memory only, as #294 says, so after a restart the first
restored round per peer may air up to two DMs the far board took before the restart, behind its probe's ack. Their
new acks mark them and stop it. A late ack, after the deadline's no-outcome, carries no flush, the same as a
catch-up's: the backlog waits for the next round.

Tests: `LoraDirectTransportTest` (the re-probe's backlog: a hearing inside the gap, then the pulled-forward round airs
both; a ✓✓ before the flush; a board-taken older DM leaves the probe alone),
`MeshcoreDirectLabTest.aBoardThatWasOffIsHeardAgainAndTheHeldDmLands` and
`LoraDirectLabTest.aBoardThatWasOffIsHeardAgainAndTheHeldDmLands` (both stranded DMs land over LoRa within one gap).
Device trial owed: the strand recipe in `.agents/context/lora-bridge.md` on MeshCore and on Meshtastic boards: the
older DM lands within a minute of `lora reprobe … (+1 after its ack)`, `loraDirectResent` climbs by two, and nothing
re-airs at the next round. A phone-away control (board on, Knit force-stopped) logs the probe with no suffix.

### Amendment (2026-11-19, draft): a typed DM is never held behind the re-probe

**What was observed.** Field test 2026-11-19, the Pixel 9 out, the Pixel 7 in the lab, both on MeshCore V4 boards. The
P7's coalesced ✓✓ for the P9's first DM was the P7's only LoRa send. Its flood reached the P9, the ack back was lost, so
`settle` marked the P9 unreachable. The P7's reply, typed at 20:32:52, had parked behind that ✓✓'s flight
(`LoraDirectPolicy.mustWait`) and was dropped to the source on the failure (`direct.unpark`). Nothing re-offered it but a
hearing of the P9, and none came over LoRa, or the re-probe, `LoraReprobe.BASE_MS` (15 min) after the offer. It arrived
over Wi-Fi Aware once the P9 was home. The user's rule: a typed DM always gets an attempt of its own now, and only an
idle user falls back to the re-probe. For a burst (the user's choice): when a send fails, only the newest DM typed during
it gets the next attempt; the older ones follow its ack, or wait for the next typed DM or the re-probe.

**What changed.**

- **A typed DM passes an unreachable mark.** `offer` with `DirectKind.MESSAGE` is always one the user just wrote
  (`MeshManager.sendChat`, its pending flush, a parked replay; resends go through `enqueueResend`). It is held only by a
  refusal or a missing key (`REFUSED`, `NO_KEY`), and its send-time gate asks only those (`RideGate.refusalHeld`; a ✓✓
  and a reaction keep `reachHeld`). Counted where it is queued, `loraDirectPastHold`, logged
  `lora direct past hold <id> -> <peer>`. `mustWait` is unchanged: one send in flight per peer not known reachable, which
  on MeshCore also keeps two route ladders from fighting over one contact's route.
- **A failed send hands its turn to the DM typed during it** (`LoraDirectPolicy.unparkOnFailure`). Where asking again
  could change the answer — the send ended `Unreachable` or with no outcome, or our own board refused it (pace, or its
  own reason) — the newest parked DM goes back through `offer` at once, past the mark (`lora direct next <id> -> <peer>
  (typed during the failed send, +<n> left)`); the older DMs go to the source; a parked ✓✓ is told undelivered; a
  reaction rides its signed copy. A second `PKI_UNKNOWN_PUBKEY` to the re-offer counts as such a failure too: it marks the
  peer unreachable, not keyless, so a DM typed a second later would pass the mark anyway, and the handed-on DM starts
  afresh (`afterPeerKey` false), so a burst costs at most two sends. After their board's refusal nothing retries and
  everything goes to the source as before. No time edge (the design pass's B1): `Flight.sentAt` is when the
  board took the frame, and `mustWait` also parks behind a frame still queued, in a `PKI_UNKNOWN_PUBKEY` retry gap or held
  for an `add_contact`; every failure empties the parked queue, so everything parked was typed during that send's life.
- **After a fresh DM's ack, everything held goes at once.** `catchUp`'s `after ack` trigger runs only after the
  destination's own board acked a DM the user wrote, so the unicast path is proven and the link may be up only briefly:
  up to `AFTER_ACK_LIMIT` (8, `MAX_PARKED_PER_PEER`) held DMs no board took are queued together
  (`lora resend <id> -> <peer> (after ack, +<n> with it)`), booked on the re-probe's schedule as before. `heard`, `lifted`
  and `cover lapsed` keep the newest plus ≤ 2 after its ack (`RESEND_LIMIT`): a hearing is not an acked unicast. The
  re-probe round is unchanged.
- **The flight table meters them** (the design pass's B2). MeshCore's table is two (`MeshcoreTraits.maxFlights`), and
  `LoraDirectPolicy.launch` ends the oldest live flight on a third as no outcome: an unreachable mark on the path just
  proven, a lost late ack. So a compact frame the table has no place for waits in the pacer (`LoraPacePolicy.take`'s
  `directRoom`, asked per frame against a `DirectFlightRoom` snapshot): skipped like a braked post, never asked for air,
  never a holder, room posts still going; every settle calls `onFlightEnded` and wakes the pacer, and a 30-s deferral
  (`FLIGHT_RECHECK_MS`) is the backstop, never a tick. The last place is kept for a peer the plane is not waiting to
  confirm (lora-reviewer's rounds 2 to 4): sends to a peer marked unreachable — a typed DM past the mark, the turn a
  failure hands on — and every resend or re-probe (`DirectSend.resend`) to a peer not known reachable hold at most
  `maxFlights - 1`, since on MeshCore each ends only at its deadline (up to `MAX_FLIGHT_MS`, about 7 min) and two would
  hold every compact frame to every peer, the reply to a friend beside you included. Keyed on the send as well as the
  mark because the marks are never persisted and a board loss wipes them, while the re-probe schedule is restored: after a
  launch or a reconnect re-probes to absent boards read as unknown peers. A typed DM, ✓✓ or reaction to a reachable or
  unknown peer may take the last place, and anything to a peer whose board acked this session (`REACHABLE`, written only
  by an ack this process saw and never persisted, so the restart concern does not reach it) may use both — its after-ack
  batch included. Chosen over a chain on
  `flushAfter` because it covers every source of compact frames at once — the parked replay on an ack, a ✓✓, a typed DM
  to a reachable peer — and strands nothing when the slot an ack frees is taken by another peer's frame. On Meshtastic
  (32) it never binds.
- **The app is told when a ✓✓'s compact copy did not land.** `LoraMeshTransport.onDirectUndelivered(frameId, peerId)`,
  wired to `MeshManager.onLoraDirectUndelivered`, once per send, for a `DirectKind.RECEIPT` held at the offer by an
  unreachable mark; dropped unflown for want of air (a shed, an oversize evict, a pacing NAK at the write,
  `abandonNever`, a give-up at the write) or for an unreachable mark at send; refused by our own board after it took it;
  parked behind a failed send or when the board goes; or whose own send ended unreachable or unanswered (the deadline,
  `clearFlights`, an eviction). Never for their board's refusal, a missing key, a cover, slot 0, `NOT_DIRECT` or a seal
  too long: there the signed copy is the path, and riding changes nothing. It runs on the plane's coroutines: lock-free
  map and hold updates, no I/O, no launch, no call back into the plane. `onRadioReached` gains the peer the send was for;
  its receiver may launch onto a scope of its own, never run anything inline.
- **The app's half** (`MeshManager`, `DmAckCoalescer`, ADR 054 decision 4 amended): such a ✓✓'s ids wait in a ride-only
  hold modelled on `AckSync`'s ride hold for room ticks (ADR 2026-09.aa27), never flushed on the 45-s timer, ride the next
  DM the user types inline (`inlineAcksFor`, ahead of the timed hold's ids), and what did not fit is released as one
  compact tick, with whatever the timed hold has for that author, on their board's next ack of any of our compact
  frames, a ✓✓ or a reaction as much as a DM (`LoraMeshTransport.onBoardAcked` → `MeshManager.onLoraBoardAcked`, its
  one launch onto the session scope; an implicit ack or an `INVALID` ack proof never). Before that, every compact ✓✓
  going to that author carries the held ones in the room its packets have anyway (`offerLoraTicks`: after the ids being
  flushed, never into a packet of their own), and a chunk that is never offered gives its riders back. `mesh/LoraTickIds` maps each compact tick's frame
  id to its ids, recorded before the offer since a tick held at the offer is reported inside it. A ride-only id the
  compact copy sheds goes back to the ride-only hold, never the timed one, so no flush re-seals its signed receipt;
  `DmReAckLedger` already records them answered, so the release seals none either. Bounded per author at 12 and at
  500 in all (past that the largest author's oldest go, so one author minting ids cannot grow it or crowd out the
  rest), and aged out inside the compact send window; a given-back id keeps the age it had. Counters: `receiptsRideHeld`, `receiptsRideReleased` (the ones that ride inline count
  in `receiptsCoalesced`).

**The two later release triggers (2026-11-20 field trial).** The P9's ✓✓ for the P7's 12:37 DM did not land and was
held to ride; at 12:42 the P9's next ✓✓ to the P7 landed, its board acked in 4 s, but the held one released only on an
ack of a typed DM, so the P7 showed that DM without its ✓✓ until the P9's 13:49 DM carried it, and re-flooded the DM
twice meanwhile. Riding a tick already going costs no packet; a release on a ✓✓'s ack costs one compact tick, as a typed
DM's ack already did.

**What is superseded.** In this ADR's gates, "the peer not marked unreachable" for a typed DM, and "dropped to the
source on a failure" for the newest DM typed during the failed send. In the 2026-11-04 amendment, "A ✓✓ is still never
caught up: it is the coalescer's" — it is still never re-aired by the plane, but the coalescer now holds it to ride.

**What it costs.** One attempt per typing burst at an absent board. On MeshCore that is two zero-hop airings and a
flood, plus the PATH return if it lands. A failed MeshCore attempt also spends a zero-hop write and a `RESET_PATH` of the
ladder's `MAX_LADDER_WRITES_PER_DAY` (24 per contact), so about 12 typing bursts a day; past that, typed DMs and
re-probes to an `UNKNOWN` route are refused locally (`ROUTE_BUDGET_SPENT`) until UTC midnight. Typed attempts now spend
the budget the idle re-probe relied on. On Meshtastic each burst books `AIRINGS` (5) at full price under `Ceiling.FULL`,
and a DIRECT frame the window refuses holds what ranks behind it, the user's own room posts included, for up to a
window. Behind a fresh ack up to eight DMs' airings go at once instead of three, still one admission each. The flight
table's hold: on MeshCore, compact frames to unconfirmed peers wait behind each other — one attempt at an absent board out
at a time, each up to about 7 min — while a confirmed or unknown peer's go in the last place; a third frame waits only
when both places are taken. The last place is kept from sends to peers marked unreachable and from resends and re-probes
to peers not known reachable, so two hearing-resends or re-probes to unconfirmed peers never fly at once on MeshCore;
a peer whose board acked this session may use both places, so its after-ack batch never waits behind a re-probe to an
absent board. On Meshtastic (32) it never binds. A ride-only
✓✓ that rides a typed DM whose own compact copy then fails is gone from LoRa, as with today's inline ride: the author's
re-probe re-delivers their DM, and the re-ack heals it.

Tests: `LoraDirectPolicyTest` (`unparkOnFailure`), `LoraPaceFlightHoldTest` (the flight-table hold, per frame),
`LoraDirectTransportTest` (the typed DM past the mark and at send; the ✓✓ still held and told once; a refusal still
holding; the turn at the failure, a burst's one more flight, an idle peer; B1's queued and key-gap cases; the batch after
an ack; every undelivered path and the excluded ones), `MeshcoreAfterAckBatchTest` (B2: five held DMs behind one ack on
a two-flight table, none evicted; attempts at absent boards never take the last place from a peer who is there), `MeshcoreDirectLabTest.aReplyTypedDuringALostTicksFlightGoesTheMomentTheTickFailsNotAtTheReprobe`
and `aBurstOfFiveDmsAtADeadBoardCostsAtMostTwoFlights`. The ride-only ✓✓'s own oracles are `DmAckCoalescerTest` and
`MeshManagerTest`'s. Device trial owed: today's field case again (P9 out, P7 in the lab, both on the build): P9 DMs P7,
P7 replies within a minute; the reply reaches P9 over LoRa within minutes, with `lora direct next` or
`lora direct past hold` on P7 and `loraDirectPastHold` climbing; both idle 15 minutes, no airing beyond the re-probe.
