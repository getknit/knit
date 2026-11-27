---
id: "2026-11.ry36"
slug: a-group-mesh-call-is-an-open-walkie-channel-on-its-group
title: "A group mesh call is an open walkie channel on its group"
date: 2026-11-26
topics: [calls, wire, crypto, groups]
---

# ADR 2026-11.ry36 — A group mesh call is an open walkie channel on its group

Status: Accepted (2026-11-26), debug builds only (`di/CallWiring.GROUP_WALKIE_WIRED`) until the field trial and #355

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
    beacons. One who came back hears only if it is back within a minute of the last HERE it heard, whose key its own
    phone kept as an offer; later than that it hears no one whose budget is spent until it returns.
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
  is split per sender and keyed on the proven link (#283). A member flipping leave and rejoin still forces an epoch at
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
