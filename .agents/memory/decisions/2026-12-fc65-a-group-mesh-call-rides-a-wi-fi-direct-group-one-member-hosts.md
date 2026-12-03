---
id: "2026-12.fc65"
slug: a-group-mesh-call-rides-a-wi-fi-direct-group-one-member-hosts
title: "a group mesh call rides a Wi-Fi Direct group one member hosts, and Bluetooth bridges the members off it"
date: 2026-12-02
topics: [calls, wifi, groups, bluetooth]
---

# ADR 2026-12.fc65 — a group mesh call rides a Wi-Fi Direct group one member hosts, and Bluetooth bridges the members off it

Status: Accepted (2026-12-03); in every build since 2.14.0-alpha.0 (`BuildConfig.GROUP_LANE`, `GROUP_LANE_WIRED`, the
amendment of 2026-12-03), with the multi-member device trial still owed before a stable release
(`-PgroupLane=false` turns it off). With it off no lane is raised or joined and an invite is opened but never acted on. `docs/VOICE_CALLS.md` C-3.15-16 to C-3.15-19 hold the rules as built; the
device trial of 2026-12-02/03 is `/media/walter/data/knit-trials/2026-12-02-group-lane/RESULTS.md`.

**What was observed.** A group mesh call (ADR 2026-11.ry36) sends each walkie chunk as one signed `gtalk` frame,
broadcast over the radios with one relay hop. Since ADR 2026-10.79yb's amendment (17) a group session holds no link
(C-3.15-15), so in practice every chunk rides Bluetooth LE. Bluetooth's airtime is small, and a phone whose call audio
is on a Bluetooth headset loses most of it to the headset's SCO link (#362). Wi-Fi Aware can't carry a group: its data
paths are pairwise and few, and juggling them for a group churned the radio until a phone in the call lost its access
point three times.

The trials ran on 2026-12-02 on P7, P8 and P9 (Pixel 7, 8 and 9 Pro XL), with notes and logs in
`/media/walter/data/knit-trials/2026-12-02-wdgroup-phase0/RESULTS.md`. One phone hosted a Wi-Fi Direct group through
`DirectWifiLease`, and the others joined it by credentials. Each member held one TCP connection to the host, and the
host forwarded each member's frames to the others. Delays are first copy, corrected for the phones' clock offsets.

- **Against Bluetooth.**
  - The group carried every chunk on every pair.
  - Into the phone on Pixel Buds Pro 2, p95 was 25–44 ms. Over Bluetooth alone, the same pair ran 4.6–5.2 s.
  - Between phones on the loudspeaker, p95 was 24–196 ms over the group, against 330–390 ms over Bluetooth.
  - When chunks went both ways at once, the group's copy came first on 94–99 % of them, so the Bluetooth copies were
    mostly wasted air.
- **Host to member is the slow direction** (p95 ~150–175 ms, against 25–45 ms the other way). The client's Wi-Fi power
  save holding frames is the likely cause.
- **Join.** The group came up on the host in 2.1–2.5 s, and a member joined in 2.7–6.3 s with one try. One join in
  five had its TCP connection reset just after the DHCP lease; a redial covers it.
- **Load.** One host carried two members, forwarding 925 frames and dropping none. Every group came up on the host's
  own Wi-Fi channel (5180 MHz), and no phone lost its access point.
- **Battery.** Hosting cost nothing measurable over Aware, idle with the screen off. Hosting with members talking was
  not measured.
- **A broken stack.** P7 could do Wi-Fi Direct in neither role until it was rebooted. The host's firmware never sent it
  the first EAPOL message and dropped it with reason 15 (4-way handshake timeout), with Aware on or off. A phone that
  worked earlier in the day can therefore fail at runtime, in both roles.
- **A member off the group (Phase 0b).** P9 hosted, P8 bridged, and P7 stayed off
  the group, with P7 and P9 dropping each other's Bluetooth copies to play out of range.
  - P7 heard all 91 of P9's chunks through P8 (p50 163 ms, p95 552 ms), and P9 all 92 of P7's (p50 196 ms, p95
    334 ms). Every burst played.
  - The same setup on Bluetooth alone ran p50 about 345 ms both ways. Its p95 was 482 ms up and 4.8 s down, the down
    figure from one of P9's bursts sent late.
  - The bridge took about half the Bluetooth air (704 chunk copies against 1377 on the three phones).
- **Found on the way.** #378: a member who leaves a session and rejoins it is never heard by the members who stayed.
  The bug is in the walkie's burst numbering, not the lane.

The maintainer decided on 2026-12-02:

- **A Wi-Fi Direct group, not the system hotspot.** Knit picks the group's name and passphrase and sends them sealed
  over the mesh, as direct transfers and 1:1 Direct calls already do, so nobody gets a join prompt.
- **Pausing Wi-Fi Aware for the call is fine.**
- **Prefer Wi-Fi for groups, possibly require it,** to be decided after Phase 0. This ADR proposes an answer (below).

**What changes.** A group mesh call carries its audio over a Wi-Fi Direct group whenever one is up. Bluetooth carries
the call until the group forms, and afterwards only what the group can't reach.

- **No new capability bit.** The group call's own `CAP_GROUP_WALKIE` covers this. The group walkie has never left the
  lab, so no build in anyone's hands carries the bit without the group. A lab phone on an older build reads no invite
  and is bridged like any other member off the group.
- **One member hosts.** The phone that starts the session hosts if it can. Otherwise a member that can host, and has
  heard no invite within a few seconds of joining, raises one, and glare (below) settles two that did so at once.
  - Whether a phone can host is its own call, never announced: it passes the hosting guard (ADR 2026-10.w3dw) and has
    the radio free (`DirectWifiLease`; a transfer or a 1:1 Direct call holding it means no). Its invite is the
    announcement.
  - The host puts the group on its own Wi-Fi's channel, within ADR 2026-11.8zm5's usable-channel mask.
  - Two groups for one session resolve on facts every member can check, never a count a host reports about itself. A
    group that already has members is kept. Between groups raised at once, the host with the smaller node id wins, and
    the other's members move over. A host's invites are bounded (one per talk key, plus the cadence below), and extras
    are dropped and counted.
  - When the host leaves, the call falls back to Bluetooth at once. The member with the smallest node id on the
    lane's last roster that can host raises the next group.
- **The invite rides the call's own keys.** The host announces its group's name, passphrase, lane port and lane key in
  a `gcall` sealed under its current talk key.
  - Only members in the session can open it. It costs no group-ratchet step, so ry36's epoch and rekey budgets are
    untouched.
  - The host re-seals the invite under a fresh frame id on every send. It sends it right after each of its HEREs, always
    over the radios as well as the lane, and again when it hears a HERE from a session member not on its lane. An
    invite that reaches a member before the key it needs is held for the walkie's freshness minute and opened when the
    key comes.
  - A member takes an invite only under the host's newest key and only if it is newer than the last it took, so a late
    or re-aired one never moves it back.
  - The lane key rotates with the host's talk key. What shuts the lane to a member who left is the host's membership
    check at admission (below), not the rotation: past ry36's rekey budget the key doesn't rotate, and the member who
    left can still open the invite, as it can the beacons (ry36's residual).
  - The passphrase changes only when a group is raised again.
  - The form is additive: a lab build from before it ignores it and stays on Bluetooth. The exact fields are settled in the
    implementation's wire pass under `docs/WIRE_COMPAT.md`.
- **The lane.** Each member holds one TCP connection to the host, from inside the group's subnet, sealed per
  connection.
  - The two ends swap fresh nonces, and each direction is sealed with AES-GCM under a key derived from the lane
    secret and both nonces, with counter nonces, as the 1:1 call's lane (`call/CallLane`) does. A recorded connection
    can't be replayed, and anyone holding the Wi-Fi passphrase (a member who left, say) can read or inject nothing.
  - Admission is by identity. The member's first frame is signed with its identity key over the session, the host's
    key id, both node ids and both nonces. The host admits it only if it is a current, accepted, unblocked member in
    the session, keeps one connection per member, and answers signed in the same way, so a member knows its host too.
  - Frames are the signed, sealed `gtalk` and `gcall` envelopes as they are, plus the lane's own control frames. Before
    the host forwards or delivers a frame, it checks the frame's signature under its sender's pinned key, its freshness
    and that the sender is in the session, and only then takes a dedup slot by frame id. It meters each connection and
    closes one that floods. Checking costs no decrypt, so the host still forwards before opening its own copy.
  - A frame that arrives over the lane reaches the router with its hop spent and under the lane's own source tag, never
    its sender's id. So it adds no Bluetooth relay, spends no radio link's walkie budget, and never counts as radio or
    presence evidence.
  - The lane pings once a second. Three seconds of silence ends it, and a member redials while its group holds.
- **A member on the group sends its chunks over the group alone.** It relays no call chunk over Bluetooth. A chunk it
  first hears over Bluetooth (from a member off the group) it pushes up the lane once its own pipeline has verified it
  and placed it in the session, and the host's dedup absorbs the copies. The beacons are the exception: HERE and LEAVE
  keep going over Bluetooth at their cadence (and over the lane too), so who is in the session never depends on the
  host. A frame addressed to one member goes over the radios unless that member is on the lane.
- **Liveness.** A member on the lane that hears a lane member's HERE over Bluetooth but none of that member's frames
  over the lane for two beacon periods takes the host to be dropping frames, and goes back to the radios.
- **Bridges reach the members off the group.** A bridge is a member on the group that also sends every call chunk it
  gets over the lane out over Bluetooth once, hop spent, and its own chunks the same way. One broadcast reaches every
  off-group member near it.
  - The host assigns bridges. The members off the group are those in the session's HERE roster but not on the lane.
  - Each lane member reports, over the lane, which off-group members it hears directly over Bluetooth. The host picks
    the fewest bridges that cover them all.
  - The host passes over a member whose call audio is on a headset (SCO), and prefers members with more battery.
  - None of this crosses the Bluetooth wire: the reports and assignments are lane frames.
  - The route stays one Bluetooth hop from the lane, which keeps ry36's one-relay rule if a hop over the lane doesn't
    count.
- **Losing the group mid-call.** A member whose lane goes quiet goes back to sending over Bluetooth at once. Its next
  HERE shows it off the lane, so the host assigns it a bridge, and it redials in the background.
  - A member whose join fails as P7's did (repeated reason-15 drops, or no lane after three tries) stops trying for
    the rest of the session. It stays bridged.
- **Off the group by design.** These members are bridged like any other, and the call never refuses them:
  - lab phones on a build from before this;
  - phones that can't join (a broken stack, as P7's was);
  - phones whose radio is held for something else;
  - iPhones (iOS has no Wi-Fi Direct).
- **Proposed answer to "prefer or require".** The group is the call's path for every member that can join, and the
  bridges serve the rest. Nobody is kept out of a call for lacking Wi-Fi Direct. "Required" would leave out every
  iPhone and every phone like P7, and the bridge makes that unnecessary.

**Leaves room for a LAN path (out of scope here).** Members already on one Wi-Fi network could carry the call over that
network instead of raising a group, through a Direct Link that rides an existing LAN (the direct links of ADR
2026-10.a5yj, `mesh/inet/`; today a group chunk never takes a direct link, C-3.15-15). That is a later ADR. This design
keeps it open:

- the lane is only a path for the call's signed, sealed frames, so a LAN path can carry the same frames;
- the host's duplicate drop is by signature, so it holds whatever path a frame arrived by;
- the bridge rules read "on the lane" as "on a fast path to the others", whichever path that is;
- whether members on one LAN skip raising a group, or use both, is that ADR's question.

Rejected:

- **The system hotspot (`LocalOnlyHotspot`).** Its credentials are random, so every joining phone shows a system dialog,
  and a client gives up its own Wi-Fi.
- **Wi-Fi Aware data paths for a group.** They are pairwise and few, and juggling them churned the radio until a member
  lost its access point.
- **Sending every chunk on the group and Bluetooth together.** The group's copy came first on 94–99 % of chunks, so
  the Bluetooth copy mostly spends the air a headset phone needs.
- **Every member that hears an off-group member bridging for it.** One broadcast already reaches every off-group member
  near a bridge, so each extra bridge only multiplies Bluetooth airtime.
- **An unsealed lane, admitted by the transfer's client proof.** The first draft. The design passes (crypto and
  security, 2026-12-02) found that the proof is a fixed value anyone holding the lane secret can mint for any node id,
  that a passphrase holder can read and replay it off a WPA2-PSK group, and that the lane's control frames would steer
  the call in the clear. A seal per connection costs one AEAD per frame per member on ~300-byte frames.
- **Glare by the number of members a host reports.** A hostile member could claim any count and pull the session onto
  its group.
- **A capability bit of its own.** The group call has never left the lab, so the bit it already has can mean "and
  reads the Wi-Fi invite" at no cost. A second bit would be one more send-time gate with nothing to tell apart.
- **The invite on the group ratchet** (a field in the HERE). Each new invite would cost a seal, and after a departure an
  epoch, out of the budgets ry36 rations for the chat.

**What it costs.**

- **Wi-Fi Aware is dark on every member on the group for the whole call.** Messages and custody ride Bluetooth
  meanwhile. Whether the mesh's own frames should ride the group during the call is open.
- **The host is a single point.** Its leave drops everyone to Bluetooth for the length of a new join, about 3–6 s by
  Phase 0's numbers.
- **The group's name is visible on air**, as a transfer's and a 1:1 Direct call's are.
- **The group's name stays on air for the whole call,** where a transfer shows it for seconds: a scanner learns a Knit
  call is running here. Whether the host's P2P address repeats across calls and reboots (which would link the phone
  across places) is owed to a capture.
- **Every lane member can see who speaks and when.** It is a call member anyway.
- **What a hostile host can still do.** The host is a call member, and the lane trusts it to forward. The liveness check
  counts only frames their senders signed, so a host can't fake a member's presence, but it catches only a member the
  host drops entirely. A host can still drop one member's chunks while forwarding its beacons, or leave a member off
  the roster it sends the others, and that member is then not heard on the lane for the rest of the session. It can
  also choose bridges badly within what the members' verified uplinks support. It can't forge, read past its
  membership, or keep a member off the Bluetooth beacons. A per-type check (a member heard speaking over Bluetooth
  whose chunks never come over the lane) is left for a later change.
- **A lane member relays no group's call frames over the radios,** not only its own session's: a chunk names no group,
  so the router can't tell them apart. A phone on a lane stops relaying a neighbouring group's walkie for as long as it
  is on it.
- **Not covered.**
  - A member two Bluetooth hops from the nearest member on the group stays out, as today.
  - An off-group member whose only reachable member is on a headset gets roughly Bluetooth-alone audio, ~5 s at p95
    in Phase 0, or worse.
- **Not measured.**
  - More than two members on one host.
  - Host battery with members talking.
  - A member walking out of range.
  - A switch between loudspeaker and headset mid-call.
  - Host-assigned bridges: the trial set the bridge by hand.
  - P8's access-point drops on 2026-12-02. They came with no group up, so they don't count against this, but the cause
    is open.
- **The trap.** #378 must be fixed before this ships. A member who drops off the group and rejoins the session falls
  into it, and the lane makes rejoins more common.
- **What keeps it true.** Guards owed with the build:
  - a loopback lane test: a host and two members, forwarding, the duplicate drop, a wrong key refused, and the lane key
    rotating with the talk key (the trial's `GroupLaneTrialTest` covers the first three);
  - a bridge-assignment test: set cover, SCO members passed over, reassignment when a member drops off;
  - a `mesh/lab/` scenario in which an off-group member, bridged, hears every burst and is heard, ending in
    `assertConverged`;
  - a device trial with more than two members, a member walking out, the host leaving, battery while talking, and a
    mid-call headset switch.
- **Behind a flag.** The build sits behind a debug-first flag until that trial passes.

## Amendment 2026-12-03 — an alpha ships it

**What was decided.** The maintainer turned the lane on in release builds for 2.14.0-alpha.0, ahead of the device
trial this record set as its gate (more than two members, a member walking out, the host leaving, battery while
talking, a mid-call headset switch), on the three-phone trial of 2026-12-02/03 and with #378 fixed. Group mesh calls
reach alpha testers in the same build (ADR 2026-11.ry36's amendment of 2026-12-01), and the lane is what makes them
usable on a Bluetooth headset. An alpha reaches testers who chose it, and the trial it skips stays owed before a stable
release.

**What changed.** `groupLaneInRelease` defaults to on, so `BuildConfig.GROUP_LANE` follows `GROUP_MESH_CALLS` in every
build (off in the slim APK with it); `-PgroupLane=false` still turns it off. A release build therefore raises and joins
lanes, sends and acts on lane invites, and bridges members off the group, as C-3.15-16 to C-3.15-19 say.

**Still owed before a stable release.** The device trial above, and the guards listed under "What keeps it true" that
the build has not yet landed.
