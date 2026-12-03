---
id: "2026-12.fc65"
slug: a-group-mesh-call-rides-a-wi-fi-direct-group-one-member-hosts
title: "a group mesh call rides a Wi-Fi Direct group one member hosts, and Bluetooth bridges the members off it"
date: 2026-12-02
topics: [calls, wifi, groups, bluetooth]
---

# ADR 2026-12.fc65 — a group mesh call rides a Wi-Fi Direct group one member hosts, and Bluetooth bridges the members off it

Status: Proposed (2026-12-02). Nothing is built on main. The Phase 0 and 0b trials ran on the uncommitted branch
`trial/wdgroup-phase0`; the brief is `.private/docs/GROUP_CALLS_WIFI_DIRECT.md`.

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
  - Two groups raised for one session at once resolve as ry36's glare does: the group with more members wins, then the
    host with the smaller node id. The losing host's members move over.
  - When the host leaves, the call falls back to Bluetooth at once. The member with the smallest node id on the
    lane's last roster that can host raises the next group.
- **The invite rides the call's own keys.** The host announces its group's name, passphrase, lane port and lane key in
  a `gcall` sealed under its current talk key.
  - Only members in the session can open it. It costs no group-ratchet step, so ry36's epoch and rekey budgets are
    untouched.
  - The lane key rotates with the host's talk key, so a roster change that rekeys the call also shuts the lane to a
    member who left. That member may still know the Wi-Fi passphrase, but it can't pass the lane proof or open a newer
    chunk.
  - The passphrase changes only when a group is raised again.
  - The form is additive: a lab build from before it ignores it and stays on Bluetooth. The exact fields are settled in the
    implementation's wire pass under `docs/WIRE_COMPAT.md`.
- **The lane.** Each member holds one TCP connection to the host, admitted by the transfer's client proof under a
  group-call key domain, from inside the group's subnet.
  - Frames are the signed, sealed `gtalk` and `gcall` envelopes as they are. Each carries its own seal and signature,
    so the lane adds no cipher of its own: unlike a 1:1 call's lane (`call/CallLane`), it has nothing to hide that its
    frames don't already hide from a non-member.
  - The host forwards each frame before opening its own copy, and drops one it has already forwarded, by signature.
  - A frame that arrives over the lane reaches the router with its hop spent, so it adds no Bluetooth relay.
  - The lane pings once a second. Three seconds of silence ends it, and a member redials while its group holds.
- **A member on the group sends its chunks over the group alone.** It relays no call chunk over Bluetooth. A chunk it
  first hears over Bluetooth (from a member off the group) it pushes up the lane, and the host's dedup absorbs the
  copies.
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
- **A sealed lane per member, as the 1:1 call's lane.** The frames are already sealed and signed end to end. A
  per-direction cipher would cost the host a decrypt and re-encrypt per frame per member and hide nothing new.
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
- **Every lane member can see who speaks and when.** It is a call member anyway. A non-member on the Wi-Fi group with
  an old passphrase can't pass the lane proof.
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
