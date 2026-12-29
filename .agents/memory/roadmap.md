# Roadmap / out of scope (deferred, by design)

What's deliberately deferred, and what has since shipped. Update this as scope lands (the BLE + digest-pull
notes below moved from "deferred" to "implemented" — that evolution is why this is memory, not a static
doc). **Don't start a deferred item without explicit direction.**

## Already shipped (was deferred)

- **Photo editor SHIPPED** in 2.15.0 (2026-12-12, ADR 2026-12.aubq, GitHub #25; `BuildConfig.IMAGE_EDITOR`, on in every
  build since the ADR's 2026-12-23 amendment). A staged photo, single or album tile, opens in an editor from its staged
  bytes: marker, emoji, text, opaque box, crop, quarter turn, undo and redo, Done to replace it and "Save a copy" to the
  gallery. **Still owed:** a recorded device trial of the editor. **Deferred from it:**
  editing GIFs, animated WebP, stickers and videos; editing a photo offered over Wi-Fi Direct; multi-line text; the
  knit-ios parity (no wire change, so not a paired change).

- **Post-quantum key agreement, Phase 1a and 1e BUILT** (2026-12-04, ADR 2026-11.d97g's amendment of that day,
  getknit/knit #68; on `feat/pqxdh` behind `BuildConfig.POST_QUANTUM`, on by default in debug builds since the
  interop run with knit-ios passed, 2026-12-05, and off in release builds until a later order turns it on there, the
  ADR's 2026-12-06 amendment). Between two phones whose post-quantum is on, a DM session's root mixes an ML-KEM-1024
  secret into X3DH (crypto scheme v4 until the session confirms), existing classical sessions re-root on their own, and
  each phone publishes, in a non-custodial `pqkeys` frame, an ML-DSA-87 identity key derived from its Ed25519 seed that
  peers pin once and that locks them against a classical downgrade. **Still owed:** the vectors, the mesh-lab
  scenarios, the interop run, the flip and trials T1 to T3; the knit-ios half (knit-ios ADR 2026-12.w2fp, #70 there).
  **Deferred from it:** 1b (a post-quantum pair secret for the LoRa compact DM, which stays classical and is
  disclosed), 1c (the X-Wing link key share), 1d (hybrid TLS, calls' DTLS-SRTP, a stronger backup recovery key), safety
  number v2 and the contact card's `pq` field, Phase 2 (mandatory at the wire break, `docs/NEXT_WIRE_BREAK.md` item 17)
  and Phase 3 (post-quantum healing).

- **Screening names BUILT** (2026-11-14, ADR 2026-11.y4pc) — your own name and status are refused when set, and
  everyone else's name, status, group name and board long name are drawn as the alias, blank or the members' title
  while Content filtering hides them, through the word lists and `NameScreen` (no toxicity model). **Still owed:** the
  knit-ios half (a paired change, against `vectors/name-screen-v1.json`). **Deferred from it:** a commons room's name
  and names frozen into `@mention` text; recall on run-together lowercase handles built on terms a real word holds
  (`bigshit`, `niggerbitch`), which needs a covering list per term rather than the embeddable rule; and turning
  Content filtering on re-labelling notifications already posted, whose senders' names `MessageNotifier`'s history
  keeps until they are dismissed (watch the toggle in `ConversationShortcutSync`).

- **A screen-on lonely node relaxes its Bluetooth scan BUILT** (2026-09-21, ADR 2026-09.w3xk, work item #65) —
  past the three-minute window a screen-on node on battery idles 60 s between its 12 s BALANCED windows
  (≈ 4 % receiver duty from 12.5 %); charging never relaxes. **Still owed:** the device trial in the ADR (the
  `bt scan lonely:` lines are its oracle). **Deferred from it:** the same for the Wi-Fi Aware re-arm —
  `NanLonelyPolicy` keeps a screen-on lonely node at 8 s / 15 s (ICM ≈ 100 %) on purpose, because the only
  relaxed tick it has for that case is the 30 s duty cycle and ICM is lit 30 s per re-arm; it needs a tick of its
  own (≥ 60–120 s) and a re-run of ADR 2026-09.kb68's trial.

- **The mesh pauses from its notification BUILT** (2026-09-20, ADR 2026-09.wz99) — `Pause 15 min · Pause 1 hour
  · Stop` on the running notification, `Resume · Stop` on the paused one, a "Mesh paused until …" banner on the
  chat list; the service stays foreground, `MeshManager` goes down, and two inexact alarms plus every start
  bring it back. Stop is sticky the same day (the ADR's amendment): opening the app no longer restarts a
  stopped mesh, and the banner's stopped form carries Start. Device-verified the same day on the Pixel 3 (resume 32 s past the deadline on an awake phone;
  reinstall mid-pause, banner Resume and Stop-while-paused all as designed). **Still owed:** the resume delay
  from deep Doze and a reboot mid-pause. **Deferred from it:** a 12 h / "until tomorrow" span — the shade shows three
  actions and Stop keeps its seat, so a third span needs an in-app surface (a Settings row or the banner's
  menu); a "Paused until …" line on Diagnostics' status (it still reads the transports' last health).

- **A phone whose Wi-Fi drops when it initiates stops initiating BUILT** (2026-09-19, ADR 2026-09.m8kc, work
  item #78) — `NanInitiatorPolicy` counts a Wi-Fi blip within two minutes of an unlinked initiate of ours as a
  strike, holds the initiator role at three, journals it by build+ROM stamp, probes once a day, and Diagnostics
  says so with a Try again. Device-verified the same day on the P3 (one natural strike, the rest injected; the ADR
  has the log). **Still owed:** the initiator-link refund on hardware. **Deferred from it:** bgk3's follow-up, re-attaching directly on the STA drop
  that silently kills the Aware client — `onStaLost` is now the signal, but it is a recovery for a blueline-only
  fault, and a session cycle on every healthy phone that walks out of AP range is the price; build it only if a
  second device class shows the silent death.

- **The mesh service asks for the location foreground type on API 29–32 BUILT** (2026-09-18, ADR
  2026-09.535d, work item #62) — `meshForegroundServiceTypes` claims `connectedDevice|location` on the tiers
  where `requiredRadioPermissions` rides the location grant, `NanSessionFault` tells a location refusal from
  a dead Aware client, and the transport holds it as `TransportHealth.ForegroundOnly` instead of re-attaching
  45 times in four minutes. Device-verified the same night on the Pixel 3 (`curCapability=L--N` off screen,
  zero refusals over 25 min, the latch and the heal retry exercised through a forced app-op; the ADR has the
  numbers). **Still owed:** a real reboot-without-opening (the P3's `adb tcpip` does not survive one), the
  Play upload check that the manifest's `location` attribute alone raises no location-FGS declaration, and a
  re-run of ADR 2026-09.kb68's lonely-node trial on the P3, which this masked (every re-attach reset
  `lonelySince`). Two suspects it surfaced, filed as #76 and #77: `canReclaimForegroundService` reads
  `PROCESS_STATE_RECEIVER` as `IMPORTANCE_SERVICE`, so `BootReceiver`'s start was refused on an unexempted
  phone despite ADR 043 calling it exempt — **fixed 2026-09-19** (ADR 2026-09.29dw, `MeshService.startFromBoot`
  skips the pre-check; the reboot-without-opening device run is still owed); and the NAN responder's
  `onUnavailable` re-file has no backoff (174 re-files in 130 ms on the P3).

- **Supervised and managed phones are named SHIPPED** (2026-09-16, ADR 2026-09.a8ud) —
  `ui/DeviceSupervision.kt` reads Family Link's supervision profile owner or any other management signal
  into one enum; the onboarding
  rows, the location / mic / camera gates (one shared `PermissionDeniedDialog`), Settings and Diagnostics say
  who may hold a greyed-out grant and where. Built on a Pixel 8 trial that showed Family Link's pauses and
  downtime leave the running foreground service alone, so no restart machinery was needed. Device-verified
  the same day (Settings, Diagnostics, the pin's dialog on the Location-denied Pixel 8), and the ATF suite
  passed 25/25 on a rooted API 34 `aosp_atd` AVD given a user restriction (`adb root` + `pm
  set-user-restriction no_config_date_time 1`) so the Managed lines rendered — the Play-store AVDs refuse
  that command. No finding on the new rows.

- **A Restricted battery setting is shown for what it is SHIPPED** (2026-09-14, ADR 2026-09.gc3m, the
  follow-up ADR 2026-09.f69x deferred) — `ui/BackgroundBattery.kt` reads the three-position setting
  (`ActivityManager.isBackgroundRestricted()` over the exemption), Settings' battery line says allowed /
  optimized / restricted with the one action that can move each, and the onboarding battery row lands on
  "Open settings" with its own hint instead of offering an exemption prompt that cannot lift Restricted.
  **Still owed:** the device trial (a Restricted phone opening Settings and the permissions page) and the ATF
  pass over the new rows.

- **An in-app light/dark override SHIPPED** (2026-09-09, ADR 2026-09.v5ck, superseding
  ADR 2026-09.m9h8's closing paragraph) — Settings carries a System / Light / Dark segmented control,
  defaulting to System. Built on `UiModeManager.setApplicationNightMode` rather than in Compose, so the
  choice moves the app's own `Configuration` and the launch window, `isSystemInDarkTheme()` and
  `enableEdgeToEdge()`'s bar polarity all follow it without `KnitTheme` or `MainActivity` changing at all;
  `MODE_NIGHT_AUTO` clears the override, which is what makes "System" reversible. **Hidden on API 29-30**,
  which have no per-app night mode and no route to the launch window, so an override there would re-create
  issue #2. **Still owed:** the device trial (a cold launch with Dark pinned on a light phone is the whole
  point) and the ATF pass over the segmented control.

- **Sealed DM-form chat rides the NAN coordination plane** (ADR 2026-09.7463,
  `docs/DM_COORDINATION_PLANE.md`) — `FrameFanout.shouldFastSend` admits the DM form `shouldFastFanout`
  excludes, wired at origination and the inbound re-fan (split-horizoned on `fromNodeId`), **targeted at the
  addressee, never fanned**. Closes the gap the ADR 2026-09.9dnk wedge exposed: with no NDP and no
  Bluetooth, broadcast room chat flowed while every DM, group-key seed and `CTL_GROUP_KEY_REQ` sat
  undelivered in custody. Shipped with `MeshMetrics.nanOwedNoLinkPeakMs` — **do not drop that gauge as
  unused**, it is the replacement for the symptom this removed (a wedge now presents as "works, slightly
  worse" rather than stopping DMs). Group-form chat and the spool plane are deliberately untouched.

- **The BLE side channel is BUILT** (2026-09-16, ADR 2026-09.sjaa; knit/knit-next#13) — the BLE analogue of
  the NAN coordination plane's fast fan-out: `shouldFastFanout` frames plus room typing on non-connectable
  extended-advertising pages (`mesh/bluetooth/BleSideChannel`, one `FastFrameCodec` unit per 236-B page,
  two sets, 12 s dwell), gated per peer on the flags byte the presence advert grew (`BleAdvertPayload`
  23 → 24 B). Internal to `BluetoothMeshTransport`, which now declares `hasFastPlane`. Debug-only until the
  trial below runs.
- **The Bluetooth LE plane is implemented** (`mesh/bluetooth/`) and runs *simultaneously* with Wi-Fi Aware
  behind `CompositeMeshTransport` (wired in `di/MeshModule.kt`): BLE advertise/scan presence + persistent
  L2CAP CoC data links, *preferred* over NAN's ephemeral NDP, with per-peer escalating connect backoff and
  A2DP-audio instrumentation. It is a co-plane, **not** a fallback, and BLE-capable devices use it
  regardless of Wi-Fi Aware support.
- **Digest/pull anti-entropy** — the cue-plane `StoreDigest`/`DigestTracker` + the data-path
  `LinkFraming.Type.DIGEST` id-diff (`docs/DIGEST_PULL_REATTACH.md`).
- **Inbound key-request** for a frame received from a not-yet-pinned sender (the inbound complement of
  retransmit-on-key-arrival) — now `KeyExchange`; see `context/store-and-forward.md`.
- **R8 obfuscation (name mangling)** is enabled on release/staging (was shrink + optimize only, behind
  `-dontobfuscate`). The wire stays safe by construction — kotlinx.serialization compile-time descriptors +
  the frozen wire/identity DTOs pinned unrenamed in `keepRules/knit-r8.keep` — and `FileKind`'s file-header
  token is decoupled from its enum constant name (`FileKind.wire`). See decisions ADR 012. The broad library
  `{ *; }` keeps are **no longer deferred**: ADR 050 dropped the Tink / ARSCLib / apksig ones (97% rates,
  dex 9.9 → 6.0 MB) and added `scripts/r8-dex-gate.sh` to CI so a library's consumer keep rule can't quietly
  undo it. Still pinned by choice: `net.zetetic.**`, `org.tensorflow.lite.**`. ARSCLib's platform copies
  (`org.xmlpull.v1.*` and two `android.*` interfaces) are stripped before R8 instead of pinned (ADR 050's 2026-10-29
  amendment, GitHub #59).
- **Forward secrecy for DMs is implemented** — the epoch-rekey ratchet (crypto scheme v2,
  `docs/FORWARD_SECRECY_RATCHET.md`; ADR 016): X3DH-style bootstrap off a signed prekey published in the
  profile, per-epoch X25519 rekeying, session state in the `ratchet_*` tables, capability-gated dual-stack
  (v1 static wrap remains for groups and pre-ratchet peers, and inbound v1 is accepted forever). Also
  supplies the `pairwiseRoot` export the internet-relay scope derivation consumes
  (`docs/SPOOL_PROTOCOL.md` §3, `ScopeCrypto`).
- **The spool (internet-relay) protocol is specified** — `docs/SPOOL_PROTOCOL.md` (ADR 019, public,
  normative) plus the pure reference implementation and vector anchors (`mesh/crypto/scope/`
  `ScopeCrypto`/`SpoolPow`, `mesh/spool/` `SpoolRecords`; API-only, zero runtime consumers). Names
  committed: spool / scope / `ScopeSync` / `knit-spool` (AGPL-3.0).

- **The spool heal is dirty-driven, and so is the scope derivation** (2026-09-18, ADR 2026-09.wa79). A
  round now runs on a moved digest, a delivery, a direct push, a custody change or the 60 s tick, with one
  custody read per round; a dead relay backs off to 15 min, no dial with no route, and the socket pings
  every 4 min on cellular. ~~**Deferred:** moving `ScopeSync.reconcile`'s 15 s scope derivation onto
  events~~ — **done 2026-09-20** (work item #75, ADR 2026-09.dcah): `RatchetSessions.rootChanges`,
  `IntroSync.onPairsChanged` (the pair set and a pending peer's pin), the own group-root mint, and the poll
  at 60 s as the net under the calendar-only transitions; no lab poke was needed. **Still deferred**, in
  `knit-spool`: the daemon's own 30 s ping still wakes a cellular modem; an additive client→spool hello
  hint (`pingS`, spool clamps, absent = today) plus a spec line would let the client's four-minute cadence
  hold end to end.

## Still deferred (by design)

- **Direct links past one hop, and a LAN of their own** (2026-11-26, GitLab #237 / GitHub #66; ADR 2026-10.a5yj's
  2026-11-26 amendment). A link's offer now rides the pair's own sealed radio link, one hop, and a link beside a radio
  rides any Wi-Fi the phone is on, Internet or not. Still deferred:
  - a **multi-hop** signal through other phones (a TTL-bounded flood, never custodied), for contacts on one LAN out of
    each other's radio range;
  - a **LAN broadcast of the sealed OFFER** (both the limited and the subnet's directed broadcast, sent only on
    `NO_SIG`, never a standing beacon), for the same case with no mesh path;
  - a **LAN plane** (`LanMeshTransport` in the composite, so Wi-Fi Aware could go dormant beside a shared router), held
    back by custody's cost at hundreds of peers and cheap Sybils on one network;
  - the **blob plane's fast-route metering** (L-7-10) reading the Wi-Fi a link beside a radio rides, not the mobile data
    beside it;
  - an **IPv6-only LAN with no ULA**, where a port with no route lists nothing;
  - the **slim APK**, which still wires no links though the radio now carries their offer;
  - a `FrameTranscoder` code for `link`, which crosses a radio link as text.

- **A set of DM sessions for a pair, in place of one root** (2026-12-07; ADR 2026-12.p57z, Accepted 2026-12-08). The race,
  replacement, reset and re-root rules of FSR §7 and the pqxdh contract keep producing defects where two of them meet
  (#184, #392, #395). The proposal: a pair holds up to four sessions, a frame opens under any of them, the send
  session is recomputed from the set, and only the peer's declared loss retires one. It waited on a
  two-phone model of the rules and a knit-pair contract, and it is cheapest decided before a release turns
  post-quantum on. Handshake state read as consent (#387 and its siblings) is a separate decision it does not make.
  - **Built on `feat/session-set`** (not merged, not pushed; knit-pair contract `session-set`): contract revision 175
    with its one-minute fold (`4ef2296a1`, `33cdf677d`, `9f15a6e33`), 179 (`b1343df6d`), 178 (`00084a0ee`), 180
    (`302a5c6db`) and 177 (`bf0209285`).
  - Revisions 181 and 182, a heard loss leaves every owed declaration owed (`866b1f433`).
  - Revisions 176, 183 and 184, a lost database key marks what it answered as a state loss, and the answered record's
    caps rank a stamp ahead as now (`058d9b5e6`; Android only, save 184, which iOS builds after the handoff).

- **A LoRa trunk between two pockets** (2026-12-07; ADR 2026-12.mkne, Proposed). Two paired boards carry room,
  DM-form and group frames for every member of two stationary pockets, as an acknowledged two-party queue over
  custody, sealed under the owners' pair secret. It runs in any region: the firmware's region table places the slot,
  the board's duty and an operator cap set the budget, and the operator answers for the law. Nothing is built. It
  waits on measured frame sizes, a two-pocket lab scenario and a firmware slot read-back. Stage 1 would be Meshtastic
  on Android behind a build flag, off in release.

- **Sticker packs from other apps, and what comes after the import** (2026-12-02, ADR 2026-12.xhy9). The import
  shipped in 2.15.0, behind `-PstickerPacks` (on in every build); the Knit Kins ship from a separate,
  private gallery app.
  - **On in a shipped artifact since 2.15.0:** the emulator trials passed on 2026-12-03 (the ADR lists them); a send
    between two lab phones over the radios is still not recorded.
  - **A "Find sticker packs" link in the Play bundle only** (`bundleRequested`), once the gallery is on Play. Never in
    the universal APK: F-Droid's `NonFreeAdd`.
  - **Paid packs** as Play in-app products in the gallery; ADR 2026-10.fm8z needs a line that sold packs are not
    supporter perks.
  - **A pack id on the wire:** a phone holding the pack draws the sticker without pulling it, so it crosses LoRa in one
    packet. A paired change with knit-ios.
  - **Emoji tags per sticker** for a tray search, and **a status query** so a gallery can show which packs Knit holds.
  - **An iOS tray** for packs.

- **Stories, and the stitched ring that marks them** (2026-11-09; designed 2026-11-14 in ADR 2026-11.7527, Proposed,
  for GitHub #20). Knit has no stories or status posts yet. The design: a story to contacts is one DM-form `chat`
  frame addressed to an audience tag and sealed under an audience sender key, which the poster hands each member
  once; a story to people nearby is a Nearby room post with a cleartext marker. Both are shown for their custody
  window (24 h and 6 h) and nothing self-deletes. Every wire change is additive, with no flag day, and is a paired
  change with knit-ios.
  - **Version 1:** one standing audience ("My story"), contacts with `CAP_STORIES` only, radio only, stories that go
    either to contacts or to people nearby but not both, never on LoRa.
  - **Later:** stories over the Internet relay (an audience spool scope) and over a contact's direct Internet link
    (a `LinkPairFilter` rule); views; retraction; more than one audience; one story posted to both forms (a shared
    story id).
  - **At the next wire break** (`docs/NEXT_WIRE_BREAK.md`): item 12's 7-day DM custody gives stories a 24 h class
    of their own; item 11 settles one addressing form for groups and stories; item 15 is retraction that carriers
    honour.
  - **Still to decide:** the items the ADR lists under "Still to decide", the seen ring among them.

  When it gets them, the avatar ring that says "this person posted one" is already chosen: the maintainer picked the
  *Stitched* ring from the supporter-ring mockups and set it aside for this, after the supporter badge went after the
  name instead (ADR 2026-10.r99s, amended 2026-11-09). Its design, from the Yarnworld logo's own colours:
  - A sky-blue band (`#71A4D8`) drawn outside the avatar's circle, so the photo keeps its size and the layout
    doesn't move: ring width `size × 0.055` clamped to 2–5.5 dp, and a gap in the surface colour of `size × 0.03`
    clamped to 1.5–3 dp between the band and the photo.
  - A white running stitch along the band's centre line: stroke `max(0.9 dp, ring × 0.3)`, round caps, about one
    stitch per `ring × 2.3` of circumference (a whole number of them), each dash half its pitch minus the stroke.
    Below a 48 dp avatar the stitches dissolve into noise, so they drop out and the plain band stays.
  - A slate hairline (`#454551`, 0.8 dp) on the band's outer edge in the light theme only, echoing the logo's
    outline; on the dark surface it would not show.
  - Keep the online dot's corner (lower end, 45°) readable: the dot sits over the band with its surface-colour rim.
  - The story convention is that the ring greys or disappears once seen. Decide that with the feature, and keep
    supporter status off the avatar so the two never share it.

- **A relay phone that carries more: the custody annex** (designed 2026-11-15 in ADR 2026-11.tesy, Proposed). A
  phone in relay mode keeps the frames custody's quotas evict in a second table the digest never folds, inside the
  same 24 h. Two relays reconcile it at the lower of their size tiers and a recipient pulls from it, both over a
  link already up. Custody, the digest and the cue plane are unchanged, so it is additive. Sizes, the group pull
  and attachments are undecided, and nothing is built. Larger limits for every phone stay with
  `docs/NEXT_WIRE_BREAK.md` item 12.

- **Shared pinned messages** (GitHub #42, ADR 2026-10.2r7e, 2026-10-28). v1 pins are local to the phone that made
  them: a `pins` row (`PinEntity`, keyed by message id, deleted on unpin), at most `PinRepository.MAX_PER_CHAT` per
  thread, a bar under the chat's title, nothing framed. Left out on purpose, and each still an open "Still to decide"
  item on the issue:
  - **Pins everyone in a DM or group sees**, as a sealed control inside the chat frame (ADR 018, the reactions'
    route). It needs a schema change for what convergence takes (who pinned, an unpin tombstone, a last-writer-wins
    stamp and an orphan grace for a pin that arrives before its message), and a `mesh/lab/` scenario where two
    members pin and unpin one message apart and then meet. The Nearby room keeps local pins.
  - **Expiry** (24 h / 7 days / 30 days), a "pinned a message" thread line, and limiting pins to a group's creator.

- **Message formatting past its first four styles** (ADR 2026-10.p95v, 2026-10-24). v1 sends bold, italic,
  strikethrough and monospace as style ranges beside a plain body, picked from the composer's selection toolbar.
  Left out on purpose:
  - **Markdown-lite shortcuts** (`**bold**`, `_italic_`, `~~strike~~`, `` `code` ``). These are an input method,
    never a format: a `MarkdownShortcuts` `InputTransformation`, chained after `MentionChips`, turns a closed marker
    pair into a range as it is typed. A pure `MarkdownLite.parse` does the same at send for the notification's
    inline reply and the debug bridge. Receivers never parse markdown.
  - **Spoilers.** Code 4 is reserved. A spoiler needs a `CAP_*` send gate (a v1 receiver shows it in the clear,
    and the Nearby room cannot be gated), tap-to-reveal, and masking on every surface built from the body: the
    chat-list preview, notifications, quote snippets and search snippets.
  - **Formatting beyond the bubble:** styled notifications (`MessagingStyle` takes a `CharSequence`), quotes, and
    HTML on the clipboard so a copy keeps its styles.
  - **The iOS half,** a knit-pair change against the ADR and the `vectors/` entries.

- **A MeshCore board kind on the LoRa plane** (ADR 2026-10.jend, scope decided 2026-10-18 from a two-board spike on
  MeshCore companion v1.18.0; build shape ADR 2026-11.gsqu, proposed 2026-11-12; Stages 0–7 built on `feat/meshcore`
  by 2026-11-16 behind `MESHCORE_PLANE`; on in release builds since 2026-11-22). Parity with the
  Meshtastic plane as ADR 2026-10.rp3s narrowed it: own room posts flood in up to two elided packets under
  `Ceiling.FLOOD`, compact DMs ride as COBS-framed contact text DMs pinned zero-hop, plus the Public-channel mirror and
  board setup/restore. One plane instance per board kind over a neutral core; one board bound at a time in v1.
  - **Built (Stages 0–7):** the board-neutral seam, per-kind scaffolding, the MeshCore client and GATT,
    `meshcoreKey` / `CAP_MESHCORE_DIRECT` on the profile, the kind in the plane, the Public-channel mirror, setup,
    Forget and the radio screen with its strings. **Owed:** Stage 8's remaining lab scenarios, and the paired iOS
    change to parse and keep the profile field.
  - **Owed before release:** the board trials in gsqu's Stage 8, including a third board as a repeater and real-range
    loss outdoors, and a 157 B DM through the board's BLE notify (the one bench check a simulator can't answer);
    ~~then a registered `data_type`~~ **done 2026-11-25:** MeshCore registered `0x0160` (PR #3918, `dev` at
    `9f7e591b`) and room posts carry it (ADR 2026-11.gsqu's 2026-11-25 amendment).
  - **Deferred:** both boards at once (router preference and failover, a two-board radio screen, per-kind
    diagnostics), the Meshtastic room's reactions and MeshCore Open's `r:` form (the MeshCore room reads and writes MeshCore One's since the 2026-11-21 amendment), the lean profile and `keyreq`, one named-repeater hop, region-scope UX, the
    auto-reply, MeshCore on iOS.
  <!-- doc-lint: allow FLOOD — Ceiling.FLOOD is proposed by ADR 2026-11.gsqu and not built yet -->

- **The walkie transcript past its experiment** (ADR 2026-10.nz3g, 2026-10-09; streaming since 2026-10-14). The
  receiver writes heard bursts out as text in debug builds, as they play, from a tap-to-download Moonshine v2
  Streaming model. Left out on purpose:
  - ~~**Release.**~~ **On in release builds from 2.11.0** (ADR 2026-10.swvp's 2026-11-08 amendment; off in the slim
    APK). The reproducibility check passed for 2.11.0-beta.0 and the notices rows landed with the flip. Still owed: a
    Data Safety answer for the model download, and F-Droid's scanner on the first stable that carries moonshine-voice.
  - **Other languages.** Moonshine publishes streaming models for German, Spanish, Japanese, Arabic, Mandarin,
    Tagalog and Vietnamese (MIT), but the walkie has no language setting to pick one by.
  - **Hosting.** The nine files of each model must be uploaded to `getknit.app/models/stt/<id>/` before Download
    works (`scripts/stt-model.py --out`); until then `…debug.STT --es op sideload` is the way on.
  - **Voice-note transcripts** (ADR 2026-10.am8d, on tap and kept on the row). Still to build:
    - Searching them through `messages_fts`, which would touch the FTS triggers and ADR 2026-09.wdfz's invariants.
    - An automatic mode behind a switch.
    - The thread's names as key terms (`sttKeyterms`, as a call gets).
    - Transcribing a staged note before it is sent.

- **Group mesh calls: a group walkie** (planned 2026-11-25, branch `feat/group-mesh-calls`). Members of a group in
  range hear each other's walkie bursts. Decided with the maintainer: starting one **notifies** members and never
  rings; every group chunk is **signed**; chunks travel **at least one relay hop** and are never custodied.
  - **Phase 1, the spike** (debug builds only, `di/CallWiring.GROUP_WALKIE_WIRED`): built.
    `call/GroupWalkie.kt` (`GroupCallManager`, beside a still-1:1 `CallManager`; `SpeakerBursts`, which numbers several
    speakers' bursts in arrival order for one `TalkQueue`, and drops any over `GROUP_MAX_LAG_MS` behind), `WalkieTalk`
    serving a `TalkSession` of either kind. The first field test (2026-11-25) overloaded Coded PHY links with a
    pairwise `talk` frame per member, so the group frame was pulled forward from Phase 2: one signed `gtalk` chunk per
    link at ttl 1 under the speaker's per-join talk key, which a signed, non-custodial `gcall` beacon carries on the
    group seal (sealed once per join, re-sent every 20 s); `crypto.md`'s group walkie entry has the rules. Each group had
    one channel (`gw-<groupId>`) until Phase 2 gave every call its own session; joining opens the call screen. The call surfaces draw a session through `call/ActiveCalls`: the group's name and photo,
    who is talking, a self-managed Telecom call on the loudspeaker, Hang up leaving and Mute holding the hands-free
    microphone. Still owed: the three-to-four-phone trial (loss and delay for a neighbour and a relayed member, sender
    bytes/s, battery) whose numbers set Phase 2's beacon period and link holds. The first lab trial (2026-11-25) found a
    phone whose call audio is on a Bluetooth headset (SCO) stalls its Bluetooth links for seconds, a pre-existing walkie
    issue filed as #362.
  - **Phase 2, the wire** (ADR 2026-11.ry36, `docs/VOICE_CALLS.md` §3.15): built 2026-11-26; the 2026-11-27 trial's two
    bugs fixed 2026-12-01 (the pairwise HERE, a relay an overhear never cancels); on in release builds from
    2.14.0-alpha.0 (`BuildConfig.GROUP_MESH_CALLS`). A session id per call; HERE and LEAVE beacons; offers from the
    beacons of a session not joined; the heads-up on the Groups channel and the thread's band (notify, never ring);
    bounded glare; a rekey on each roster change; `CAP_GROUP_WALKIE`; per-link metering and verify-before-relay of both
    types; a record line; transcripts naming their speaker. Still owed before a stable release: the field trial (a member
    reached only through a relay, Coded PHY at range, loss and delay against the Phase 1 targets, battery), a clock-skew
    trial and #355's packet sizes.
  - **Group casts** (ADR 2026-12.f92p, C-3.15-20, `BuildConfig.GROUP_CASTS`): built 2026-12-03, in every build since
    2.14.0-alpha.1 (the ADR's 2026-12-04 amendment). A member casts its own frames into the group's scope for members
    no radio reaches. The three-phone trial of 2026-12-03 passed; owed before a stable release: its departure, two-hop
    chain and lane-host-casts-first legs (a fourth phone), #380 and #381. Still open: a bridge between the spool and the radios or the lane for members with
    no Internet; the pairwise HERE as a cast on the pair's DM scope; direct links for group calls.
  - **Phase 3:** more than one hop, aggregated loss reports,
    and a full-duplex live conference on a Wi-Fi Direct group among neighbours.

- **Enforcing the mesh-lab chaos job** (`mesh-lab-chaos` in `.github/workflows/ci.yml`, 2026-09-24). The first
  whole-package heavy-tail sweep failed nine scenarios on main; triaged 2026-09-24. Four are mesh bugs, filed as
  work items: **#83** a both-initiate loser's late opening DM fails AEAD and is never recovered (fixed by ADR
  2026-09.pz9g; `SessionLabTest.theLosersOpening…` runs), **#84** a relay copy seen first cancels the radio relay
  (fixed by ADR 2026-09.dcah's amendment; `InternetPlaneLabTest.aFrameTheRelayDeliversFirst…` runs), **#85** a restore racing its first link
  sends two resets and the peer refuses the second, **#86** `finishRestore` never resets group-only contacts
  (both `RestoreLabTest` scenarios, chaos-only). Four were fixture races, fixed: restart's inbound drain, a
  `receiptsSealed` / `groupSeedsAdopted` await, a relative spool band, Erin's lossy profile pages. One
  (`AttachmentLabTest`'s board case) no longer reproduces. A second sweep (seeds 2000–2009, all pre-existing)
  was triaged 2026-09-25. One more mesh bug, **#87**: a frame opened under a reset's kept `prevRoot` confirms
  the replacement session (`SessionLabTest.aForcedResetHeals…`; fixed by ADR 2026-09.pz9g, and the repro
  `aTickSealedAfterAReset…` runs). Two were #84 and #86 again. Four were fixture races, fixed: `published` returned before the
  edit's frame existed (CloneLab), custody lands before dispatch (TimeLab), Bob's own link-up re-ask
  (AttachmentLab), and an intro oracle that assumed both sides send (`twoCardHolders…`).
  The overnight soak (2026-09-28: whole-package sweeps on fresh seeds, single-JVM, three-fork and one- or
  two-core-throttled, over two worktrees) explained three of #88's four: the setup "profile edit was never
  published" is **#97** (DataStore 1.2.1 drops the update for a `data` collector that subscribes mid-write, so
  `watchProfileChanges` never sees an edit made while the mesh starts; fixed upstream in 1.3.0-alpha03; the
  catalog has pinned a 1.3.0 alpha since 2026-09-28, alpha11 since 2026-09-29 — its repro runs), the most frequent failure in a sweep until then; the
  missed-seed tick and the LoRa ride-hold tick are **#96** (a
  live-link tick whose send reaches no link is dropped as delivered, including a board node reading the
  composite's lagging `neighbors`), each also a fixture race, fixed (the scenario waits for the ticks; `unlink`
  waits for the composite and the manager). The far-board DM did not recur. The soak also filed **#98** (a
  profile frame and an avatar file landing together overwrite each other's peer-row write) and fixed three more
  fixture races — see `testing.md`, "What the overnight soak taught". #96 has an `@Ignore`d
  repro. #85/#86 are closed and the restore scenarios passed every soak iteration; with #97 fixed, the job's
  `continue-on-error` can go once a few CI sweeps come back clean, then mirror it in `.gitlab-ci.yml`.
- **A per-peer in-flight window on the Wi-Fi Aware coordination plane** (ADR 2026-09.jjhg, 2026-09-21, work
  item #81). The framework's send-queue deadlock needs eight follow-ups the framework has already timed out
  still sitting in the firmware's queue — which a burst to a peer that cannot ack fills. One message in flight
  per peer with a short, aging FIFO would keep our traffic from ever filling it. Not built with the watchdog
  because it is prevention for one of the two mechanisms only, it does nothing for a firmware that has stopped
  delivering, and it serialises a fragmented frame's parts (a latency cost that wants a device measurement
  before it is paid). Build it once a burst night with the watchdog in place still shows `mSendQueueBlocked:
  true` in the poll's `dumpsys wifiaware` — the cycle cures it either way, but a cycle mid-burst drops the burst.
- **Process recovery after a Family Link pause** (ADR 2026-09.a8ud, 2026-09-16). An
  `ACTION_MY_PACKAGE_UNSUSPENDED` receiver that restarts the mesh, with a "tap to reconnect" notification
  as the battery-Optimized fallback, was designed and then dropped: the trial showed `setPackagesSuspended`
  never stops a running foreground service and a kill while suspended comes back on the sticky restart.
  Revisit only with evidence of a suspended Knit staying dark — `dumpsys activity exit-info` is the oracle.

- **A BLE-only mesh under a parent-held Location grant on API 31–32** (ADR 2026-09.a8ud). Family Link can
  deny Location, which sits in `requiredRadioPermissions` on 29–32; on 31–32 BLE needs no location, so the
  composite *could* run one plane. ADR 2026-09.nzpr's objection stands — the transports are not
  permission-safe per plane — and the population is Android 12 kids' phones; the onboarding row names the
  parent instead.

- **A custodied frame whose delivery was cut short is never delivered here** (lab finding, 2026-09-16, GitLab
  job 4494; work item knit/knit-next#56). `InboundPipeline.onDeliver` custodies before it dispatches, on purpose (a decrypt failure still
  leaves the frame carried, the copy is durable before the flood), and `runCatching { dispatchByType }`
  swallows the cancellation too — so a session scope cancelled, or a process killed, between the custody
  insert and the message insert leaves the frame in *our own* store with no row: every peer's digest reads
  us as holding it, nobody re-serves it, and our custody never replays to our own delivery path. The lab hit
  it in `RestartLabTest.aRecipientThatRestartsWithAFrameParkedForAKeyRecoversIt` (a re-hold applied late let
  the served key through, and the restart landed mid-replay: `handler error on chat …: Job was cancelled`,
  then `carol: []` with the post in her custody). The fixture now holds through the release; the mesh gap
  stands. `replayCustodiedGroupFrames` / `replayCustodiedSeedDms` already do the recovery for group frames and
  seed DMs at heal and startup; the fix direction is the same startup sweep over every custodied chat frame
  addressed to this node or to the room that has no message row — deciding first what a *deleted* message's
  absent row should mean to it (a tombstone, or dropping the custody row on delete), since today the sweep
  would resurrect it.

- **Onboarding's follow-ons** (ADR 2026-09.nzpr, 2026-09-13 — three pages, the radio grants as the only gate,
  notifications and battery as optional rows, `onboardingSeen` for the returning phone). Named and left: a
  **Notifications row in Settings** beside `BatteryOptimizationRow` (hidden below 33, "Open settings" once
  Android stops asking) — the one gap the change opens, since a grant declined at onboarding has no in-app
  path back; a **photo step** (the crop dialog stays on the Profile screen on purpose); **per-plane degrade**
  when only one radio's grant is held (would need every `android.bluetooth.*` / `android.net.wifi.aware.*`
  call guarded against `SecurityException`); and swapping `KnitApp`'s inline nav transition for
  `KnitMotion.enterStep`/`exitStep`, the same recipe. **Still owed:** the emulator trial (deny twice → Open
  settings → grant → Start; `pm revoke` → relaunch on the permissions page; a cold contact link across the
  gate), the ATF pass over the three pages, and re-capturing the three onboarding shots (`onboarding`, `onboarding-name`, `onboarding-permissions` — website material since the 2026-09-14 listing swap; done 2026-09-14).

- **The Your mesh screen's follow-ons** (ADR 2026-09.2v2t, 2026-09-13 — the screen ships with four numbers:
  nearby now, carrying now, passed along / handed straight to all time, people met). Named and left: **streaks
  or per-week views** (two additive longs cannot answer "this week"; it needs daily buckets); a **"your phone
  carried N messages today" notification nudge** (a `Notifier` cue off the same ledger, with a cooldown like the
  open-to-chat cue's); a **home-screen widget**; **crediting `fastSend` / LoRa hand-offs** once those paths
  report whether anything left the radio (today they return `Unit`, so they are uncounted rather than
  over-claimed); **"met this week"** off `MetPeerEntity.lastMetAt` (the column is there; the collector
  conflates, so it is an eviction key today, not a last-seen surface); and **aligning the chat-list header's
  "Connected to N mesh nodes"** (`chat_connection_count`) with the screen's "people nearby" — one string, but
  `ChatScreen` reads it too and the KDoc and tests name it, so it was left out of the change on purpose.
  **Still owed:** the device trial (a third phone as carrier between P9 and P7, the carrier's numbers moving
  within a minute, a force-stop and relaunch keeping them — the same walk is pinned in the lab by
  `ContributionLabTest`, restart included) and the ATF pass over the screen.

- **App-wide search and "Search in this chat"** (shipped 2026-09-10 and 2026-10-29, ADR 2026-09.wnh6 +
  2026-09.wdfz + 2026-10.4cyt). **Still owed:** the device trial (a hit beyond the first 60 rows, from app-wide and
  from a thread's overflow; the migration's `'rebuild'` timed on real history; Back returning to the results, and
  from a scoped search to the thread with its draft intact) and the ATF pass over the field.

- **Direct file transfer's follow-ons** (ADR 2026-09.wtmz, `context/direct-transfer.md`). Shipped as a
  DM-only overflow item; four things were named and left. **The APK entry point** became peer updates (ADR
  2026-11.29m7, `update/`): the older phone asks a nearby contact for the newer build, which installs over this one.
  **Still owed:** its device trial (the ADR's), then `-PpeerUpdate=true` for a shipped artifact; offering an update
  unasked from the newer side; serving from a Play install's merged copy. **Receiver-side content screening**: nothing looks inside the
  file, which the consent sheet states plainly rather than papering over; the moderation pipeline is built
  for 8 MiB attachments in the blob store, not for a gigabyte in Downloads. A 2.4 GHz re-host
  for screen-off throughput is not needed (screen-off costs about 3%); the channel question it stood for was settled
  by negotiation instead (ADR 2026-11.8zm5). **The API 30-32
  background `createGroup` gap**, surfaced as `TransferRefusal.Background` and never seen run: the lab has
  no device below 33. Also unbuilt: a progress or completion notification, which needs a seam out of the
  deliberately-pure `TransferManager`, and a chat-list preview for a *pending* offer, which
  `ChatListViewModel` declines by the same rule that keeps notices out (ADR 2026-09.7uqe decision 4 took the
  narrow exception it needed and no more).

- **Location sharing beyond the one-shot pin** (ADR 2026-09.tss4 — a `geo:` line in the body, read only
  between the pin tap and the send). Three follow-ons were named and left: **live location** (a stream of
  positions with a stop control — every one is a message today, so it needs a rule for superseding the last
  pin and a bound on custody), a receiver-side **"Guide me"** distance-and-bearing readout (it needs the
  *receiver's* position on demand, so it must go through the same `rememberLocationGate` + consent and be
  the second — and last — collector of `LocationSource.fixes`, or it breaks the promise the disclosure
  makes), and **the Meshtastic public room** (excluded: the token has to come off the room's hard 166-byte
  counter — `MaxUtf8Bytes`, `PostLengthCounter`, `PublicPostPolicy.fit` — before the pin can be offered
  there). A static map preview was never on the table: the phone drawing the card usually has no Internet.

- **The LoRa (Meshtastic-over-BLE) plane was hidden in shipped builds, INTRODUCED at 2.5.0**
  (2026-08-24, ADR 038; flipped 2026-09-06, ADR 2026-09.6gtm) — `BuildConfig.LORA_PLANE` is now true
  everywhere and `-PloraPlane=false` rebuilds the dark artifact 2.3.0–2.4.x shipped. It gates the LoRa
  child in `CompositeMeshTransport`, the `lora` settings route + Profile row, and
  `SettingsStore.loraEnabled`. The code is **not** stripped (R8 prunes the `if (LORA_PLANE)` branches).
  Visible is not enabled: `loraEnabled` still defaults false, and the plane is inert until the user pairs
  a Meshtastic board and sets it up. **The two device trials that gated the flip — ADR 044's four-device
  two-pocket bridge run and ADR 054's airtime three-phone run — were not run, and now ride as shipped
  risk** (ADR 2026-09.6gtm records what bounds it: airtime budgets, `LOCAL_ONLY` rebroadcast, and a plane
  that is additive to custody; its third bound, `hop_limit` 0, has not held since `LoraMeshTransport.HOP_LIMIT = 3`
  landed in ec251638 on 2026-09-04 — a relaying board doubles a packet's air, and that cost is still unbudgeted).
  MVP shipped: `mesh/lora/` (pure, JVM-tested end-to-end over a fake board/air) + `mesh/bluetooth/meshtastic/`
  (the GATT client, device-verified only). Carries the Nearby-room broadcast subset (chat, reaction, ✓✓ tick,
  profile) and, since ADR 039 (2026-08-24), **sealed 1:1 DMs** — the whole DM form, receipts/reactions/ctl
  <!-- doc-lint: allow longRangeFanout — ADR 039's seam, deleted by ADR 2026-10.x9fa, named as history -->
  included — via `MeshTransport.longRangeFanout`, with class-aware queue shedding, a 15-min freshness gate,
  a bounded re-offer of carried DMs to a peer first heard, and a default-on `loraDmEnabled` switch (the
  metadata-exposure control). Group chat/meta, typing and files stay refused. **Still owed:** the
  **two-phone device trial** (pair both boards, verify a Nearby post + ✓✓ + reaction cross, then a DM + its
  ✓✓ + a reply, and a DM sent while the far board was off landing via the re-offer once it returns — all
  with the phones out of BLE/NAN range) — the GATT layer has no host test. **A DM waits for its recipient to be
  heard** (2026-10-10, ADR 2026-10.a4pm, proposed): a DM-form fan-out rides only to a peer in `reachable`, except
  one probe DM per recipient per 15 min; the re-offer (own unacked ≤ 6 on `LIVE`; relayed ones went with ADR
  2026-10.rp3s, which also added the backed-off re-probe) delivers the rest on the recipient's first hearing. **Superseded**
  (2026-10-29, ADR 2026-10.x9fa, proposed): a DM, its ✓✓ and a DM reaction ride as one compact pair-sealed unicast with
  `want_ack` to a pinned board holder with the capability; the firmware's ack and give-up replace the reach gate, the
  probe and the re-offer. Stage 2a (the LoRa half) and Stage 2b (the pair seal, `lora_direct_seen` and delivery, the
  offers in `MeshManager`, the long-range fan-out seam deleted) are built, JVM- and lab-tested. **Still owed:** the 2.8 board trial in `context/lora-bridge.md`'s DM recipe — a
  `PRIVATE_APP` unicast on the Knit secondary arrives un-PKI'd and is acked, far board off → `MAX_RETRANSMIT` →
  unreachable → cleared on hearing → delivered, one packet per DM measured, and the firmware's retry count read off the
  air. **MeshCore** gets from it the board-neutral seam (`LinkDestination`, `BoardAddr`, `PacketOutcome`), a DM form
  that fits its 164-B cap (113 B of plaintext) and the per-peer reach marks its "heard at hop 0" set plugs into. **Knit-provisioned channel
  SHIPPED** (2026-08-24): "Set up Knit channel" (or `…debug.LORAPROV`) writes the derived `KnitChannel` as a
  secondary channel over the Meshtastic admin API — the user no longer hand-configures the boards;
  region/modem-preset still set once at flash. **Board setup REWORKED** (2026-08-26, ADR 045): a single
  "Set up this board for Knit" writes the Knit channel into a free secondary slot, stretches the board's
  node-info / position / telemetry broadcasts and sets `rebroadcast_mode = LOCAL_ONLY`, all as one
  read-modify-write admin transaction, with a Restore that puts the board's own values back and switches the
  plane off (`BoardQuiet`, `spliceVarintFields`, `SettingsStore.loraBoardSetup`, `…debug.LORAPROV [--es mode
  restore]`). There is deliberately **no lighter mode and no hand-set channel index**: a board is set up for
  Knit or it is a stock Meshtastic node. The board's **primary is never touched**, which keeps it on the
  public frequency where stock nodes repeat Knit's packets for free — the reason the frequency-move design
  was reverted before shipping. **Still owed:** the on-hardware trial in `context/lora-bridge.md` — the
  frequency must be *unchanged*, the battery row must survive the telemetry stretch, and a stock node between
  two boards should extend the range.
  **The Meshtastic room is a local mirror of the paired board's slot 0** (2026-09-05, ADR 2026-09.26q3,
  superseding 2026-09.cf7a and 2026-09.7r4d): whatever the user set slot 0 to — preset, name or key — is read
  into `Conversations.MESHTASTIC` as rows on this phone and this phone only, and a post typed there leaves
  through this phone's own board on channel 0 as `TEXT_MESSAGE_APP` carrying the words alone — no author
  name (2026-09-05, ADR 2026-09.9469, which withdrew ADR 049's single exception once the board became the
  identity), still behind the first-use consent sheet. Nothing crosses Knit's mesh: no frame,
  no custody, no fan-out, no gateway election on either direction; the `meshpost` type is withdrawn and
  burned. A heard post is lined up with a contact through the bound board's node number the profile now
  carries (`ProfileContent.loraNode` → `peers.loraNode`), resolved once at ingest and frozen on the row
  (`messages.originPeerId`) so a board changing hands never re-attributes history; still an unverified match,
  rendered as such. Metered by `AirBucket.PUBLIC` (15 % of the window; since ADR 2026-10.ug4a, half the window's
  one total) plus a 30 s per-board floor, and every
  refusal is shown at the composer with the draft kept. **Still owed:** the on-hardware trial in
  `context/lora-bridge.md` (two boards, one board-less phone: the board-less phone sees nothing, a contact's
  post wears their name off the node number alone, a second post inside 30 s is refused, the title follows a
  preset change). **A DM to a set-up board is auto-answered once** (2026-09-19, ADR 2026-09.4n5p): the
  stranger's text used to die as `NOT_BROADCAST` behind a delivered tick; now `DmAutoReplyPolicy` answers it
  with one fixed unicast on index 0 (PKI to the sender's key) — once per sender per day, once per 30 s for
  anybody, out of the room's `PUBLIC` share, only from a board that ran the setup and is not on a dedicated
  slot; the per-sender memory rides `LoraPlaneSnapshot.autoReplied`. **Still owed:** a device trial with a
  stock third node DMing a Knit board (the reply arrives PKI-encrypted and once; `autoReplySent` moves;
  a second DM is `REPLIED_RECENTLY`), and
  **signature-backed confidence SHIPPED** (2026-09-05, ADR 2026-09.ggq4): the "no verdict" premise was wrong
  — both lab tags hand the phone `MeshPacket.xeddsa_signed` and the signature itself — so the profile now
  carries the board's key (`ProfileContent.loraKey`, ninth additive profile field, only while the board
  signs), the phone verifies a heard post against it (`mesh/crypto/XeddsaVerify`, the firmware's own
  `from ‖ id ‖ portnum ‖ payload`) and freezes one of four verdicts on the row (`messages.originSigned`, DB
  v12); a verified match wears a shield and opens the profile directly, a mismatch is drawn as a stranger,
  and on a signing board the composer caps a post at the 166-byte text cliff so every post leaves signed.
  Verified on the two lab phones the same day (`context/lora-bridge.md`): a post each way arrived
  `signed=true boardVerified=true` and verified, a 166-byte post included. **Still owed:** the
  `packet_signature_policy` decision — `BALANCED` is safe for the padded plane, `STRICT` loses it, and the
  recommendation is now `BALANCED` (since 2026-10-30, #243, Knit *reads* the policy and prices, pads and caps by it,
  and publishes the board key on its CRC binding whether or not the board signs — ADR 2026-09.mhs5's and ggq4's
  amendments; with 2.8.2's `COMPATIBLE` default an unsigned post from a key-advertising contact becomes the common
  case, which weighs against the downgrade warning below); seeding our own board with a contact's key (`AdminMessage.add_contact`,
  66) so `BALANCED`/`STRICT` receivers keep the contact's posts and a stale NodeDB key cannot blackhole
  them; the `heartbeat{nonce=1}` NodeInfo ping after a bind, so peers learn a fresh board's key at once; a
  warning for the downgrade shape — an unsigned post under 166 B from a contact whose profile advertises a
  key; and a mismatch / board-only verdict seen on hardware, which needs a third signer on the mesh.
  **The room is now a switch, default on** (2026-09-06, ADR 2026-09.x52a): `SettingsStore.loraRoomEnabled`
  on the LoRa settings screen beside the DM switch (the bridge switch went with ADR 2026-10.rp3s). Off, the transport drops a slot-0 chat
  packet before `onPrimaryPacket`, so nothing is judged, verified, moderated, stored or notified
  (`meshPostRefusedByReason.ROOM_OFF` climbs, `meshPostHeard` does not); the row leaves the chat list
  *including* its history, a post cannot leave the device, and the shade is cleared on the off edge. Knit's
  own frames on the bound slot are untouched. **Still owed:** the device leg — switch the room off on one
  lab phone with a `LongFast` primary in earshot and watch the two counters diverge.
  **The setup also marks the board unmonitored** (2026-09-01, ADR 2026-09.emd7): `User.is_unmessagable`
  rides the same `set_owner` as the rename, so other people's clients stop offering a board whose inbound
  path keeps only `PRIVATE_APP` as a message target; Restore clears it, and firmware older than 2.6.9 is
  left alone because it drops the field and would leave the setup looking permanently unfinished.
  **Still owed:** the device half — on a 2.6.9+ board, confirm the Meshtastic app shows the node as
  unmonitored after a setup and messagable again after a Restore, and that a pre-2.6.9 board is never
  prompted to finish a setup it has already finished.
  **A dedicated-frequency setup EXISTS but is DEBUG-ONLY** (2026-08-31, ADR 067): `ProvisionMode.SetupDedicated`
  pins `lora.channel_num` to a slot derived from the Knit channel name, and `LoraAirtime` then drops the 10 %
  politeness ceiling (the region's legal duty cycle still stands), for the isolated-fleet case where there is
  no Meshtastic neighbourhood to borrow relaying from. Refused outside US/ANZ, whose bands are the only ones
  `LoraSlot` states exactly. **Still owed before it could ever ship to release:** an on-hardware two-board
  trial on a dedicated slot (nothing has been run on real radios yet), a story for a half-converted fleet —
  a board left on the shared slot is silently unreachable and looks identical to being out of range — and a
  decision on whether the 0.5 safety factor is still right once no third party is repeating us.
  Still deferred: a **user-set/shared private PSK** (the shipped
  channel is a public rendezvous; with DMs aboard it is also what would hide their metadata — needs
  out-of-band PSK sharing, QR/URL — and, since the name feeds the slot hash, a private deployment would also
  land on its own frequency), a **periodic self-profile beacon** (a peer that only listens never
  triggers a beacon exchange or a re-offer), **Meshtastic unicast + `want_ack`** for DMs (needs a
  nodeNum↔nodeId map and a Routing `NONE`-is-success branch), **re-offer beyond the heard peer** (a
  board-less recipient behind another board-holder — the "true DM routing" deferral), an **in-app scan + bond flow**
  (the unwired scanner and bonder were deleted as dead code in a7b6e9a8 — a new one is device-only verifiable,
  and its scan must go through `BleConnectArbiter`; the picker filters bonded devices instead, ADR 040), and a **per-message
  `loraTooBig` marker** (no persisted evidence; ADR 040's composer hint covers the sending side). **The plane's
  UI SHIPPED** (2026-08-25, ADR 040): `DeliveryPlane.LoRa` + bubble glyph, the header glyph, the board-only
  picker with a channel verdict, the LoRa-only DM notice and the long-message composer hint; the board's
  battery in the status + Profile rows followed (ADR 041). See
  `context/lora-bridge.md`. **Bridging between mesh pockets SHIPPED** (2026-08-25, ADR 044): a `LoraCtl`
  gossip OFFER (tag `0x10`, ≤ 48 id prefixes, one packet), a gateway election off `foreignReachable` that
  closes the **multi-board-per-clique** deferral above, an airtime governor reading the board's region and
  modem preset, and digest-driven backfill of what a far gateway's offer shows it lacks — behind
  `SettingsStore.loraBridgeEnabled` (default on). Live traffic already crossed before this and was not
  rebuilt. **The bridge is REMOVED** (2026-10-29, ADR 2026-10.rp3s, proposed; Stage 1 of the LoRa rewrite on
  `exp/lora-rewrite`): the board is an endpoint that airs only its own user's frames — an own room post in one
  packet and own DM-form chat — with no gateway, gossip, backfill, profile beacon, relayed re-offer or room ✓✓; a
  backed-off re-probe replaces what the beacons and serves did for a silent recipient. Its trials replace the
  four-device bridge trial: **Still owed:** the board trial in `context/lora-bridge.md` — a pocket-mate's post never
  airs, an own one-packet post lands, an idle board airs no `PRIVATE_APP` over 30 min (`meshtastic --listen`, `loraSent`
  and `airtime` flat), and the strand trial (B's board off, A sends two DMs, B back on and silent → both land within
  one window with ✓✓ on A). **Deferred: "Forward over LoRa"** — a user-initiated long-press that airs one
  pocket-mate's room post on this phone's board; a second clause of `LoraFramePolicy.airs` and nowhere else, UI
  undecided. Stages 2 (compact pair-sealed unicast DMs, ADR 2026-10.x9fa) and 3 follow. **Stage 3 BUILT** (2026-10-29, ADR
  2026-10.ug4a, proposed, uncommitted): one ledger and one total with the Meshtastic room and the auto-reply capped at
  half, two priorities (`DIRECT`, `ROOM`) with the ✓✓ in `DIRECT` and no tick tail, the ledger no longer persisted and
  nothing seeded from the board, an own room post from before the process started never re-aired, and a shared-band
  brake on the board's live channel utilisation (≥ 40 %, ≤ 5 min old, off a dedicated slot) that holds Knit room posts.
  **Still owed:** the restart, brake, settings-row and auto-reply board trials in the ADR; the room's "band busy"
  notice (strings in six locales). **Airtime shaping
  SHIPPED** (2026-08-27, ADR 054): the recipient gate (a DM-form frame to a linked peer or to self never rides
  the board), a 15-min budget window at the same 5 %, a `TICK` class that sheds first and never spends a
  window's tail, coalesced DM receipts (`DmAckCoalescer`, ≤ 45 s hold, one tick per burst) piggybacked on a
  reply behind `CAP_INLINE_ACK`, and the saturated-chat notice. **Still owed:** its three-phone trial
  (`context/lora-bridge.md`). **The room ✓✓ over LoRa and the relay SHIPPED** (2026-09-13, ADR
  2026-09.y5f3, from a field day on which two room posts crossed the board in seconds and their ticks
  waited 48 min for Bluetooth): aa27's ride hold has a 60 s deadline, after which the tick goes to a spool
  the author was recently seen on (a signed `relay = false` frame pushed direct, spec §9.4 C-9.4-3) or over
  LoRa's targeted path; the instant DM receipt and the escalated group tick are rides too; every DM-form
  frame to a spool-present peer stays off the board (`coveredByInternet`, 15 min). Pinned by
  `RoomTickPlanesLabTest` over the real LoRa and spool planes in the lab. Since ADR 2026-10.rp3s the LoRa leg is
  gone: no room ✓✓ airs, and a LoRa-only author's tick waits for a link or the spool. **Still owed:** the field
  re-run of the spool leg — a spool-only author gets a room ✓✓ within ~1 min; `receiptsSpooled` and
  `loraSkippedInternet` move in `…debug.LORA`. **Meshtastic 2.8 caught up with** (2026-08-31): `LoraAirtime` now charges for
  the 66-byte XEdDSA signature 2.8 bolts onto any broadcast under 165 B (gated on the board's firmware),
  `ModemPreset` names codes 9–16 (`LongTurbo` is 2.8's new US default and is deaf to `LongFast`), `LoraRegion`
  names the duty-limited regions that were collapsing into `OTHER`'s 100 % (`EU_866` 2.5 %, `EU_N_868` 10 %,
  `TH` 10 %), and the LoRa screen warns on a preset mismatch beside the renamed-primary warning. **Bench-verified on a
  Heltec V4 / 2.8.0.7239fe8 (2026-08-31):** a wiped US board really does come up `LONG_TURBO`; the signature
  cliff is at **exactly 165 B** and `LoraAirtime` now matches the firmware's own `Packet TX:` figure to
  **≤ 1 ms** across 140–231 B; the payload cap is **still 231**; and ADR 045's provisioning transaction is
  intact, with `Config.lora` byte-identical before and after (its "never writes the radio" promise, on
  hardware). **The cliff is now a saving rather than only a tax** (2026-09-01, ADR 2026-09.mhs5): a frame's last
  packet is grown to 166 B so the board sends it unsigned — a few bytes of pad instead of 66 of signature,
  ~20 % off both the one-packet tick and the room post. Legal only on a **deflated** body, and since the
  frames with most to gain *store* (the ADR 060 transcoder already took the compressible keys out), a stored
  one-packet frame is re-deflated first for a measured +5 B whenever `LoraAirtime` prices the result cheaper.
  Not covered: fragmented stored frames, and `LoraCtl` offers (whose byte-identity the gossip suppression
  depends on). **Device-verified the same day** on the Heltec / 2.8.0.7239fe8, in two halves: the codec pads a
  real room post (`lora pad fanout:chat +46B`, `loraPadded` 0 → 1, no NAK), and a 166-byte payload leaves the
  board **unsigned** — read off a *second* board over the air as `Lora RX … encrypted len=190` / `Packet RX:
  1262ms`, against `len=255` / `1655ms` at 165 B. (That `encrypted len` line is a better instrument than
  `Packet TX:`: `len = payload + 24` unsigned, +66 signed, so it reads the signature off directly.) **Still owed:** a decision on `packet_signature_policy` (defaults to `COMPATIBLE`, so nothing is
  broken — but a user who picks `STRICT` now loses *every* frame, not just those over the cliff);
  `BoardName.stock`, which
  computes the fallback name from the node number while 2.8's default name is still MAC-derived; a second
  board for the receive half (partly answered — the USB board turned out to be a separate node that does hear
  the phone's board, though nothing on this mesh runs anything but the `COMPATIBLE` signature policy); and
  **one packet observed being both padded and unsigned** — the two halves above were measured separately
  because ADR 044's pocket election put the phone `PASSIVE` before they could be caught together. Full write-up in the private overlay. Still deferred
  here: an **IBLT/Bloom offer body** (48 prefixes is a window — the upgrade if a busy pocket's oldest frames
  start falling off it), **acknowledged backfill** (a served frame lost to the air waits for the next round),
  and **faster passive-to-active takeover** when an active gateway's phone dies without leaving
  `foreignReachable` (the 45-min `STALE_MS` is the whole blind spot today).
  <!-- doc-lint: allow LoraCtl — the retired OFFER codec, named as history -->
  <!-- doc-lint: allow LoraCtl — the shipped bridge this entry records, removed by ADR 2026-10.rp3s -->
  <!-- doc-lint: allow loraBridgeEnabled — the shipped bridge this entry records, removed by ADR 2026-10.rp3s -->
  <!-- doc-lint: allow AirBucket — the share as it shipped, superseded by ADR 2026-10.ug4a -->

- ~~**The spool plane is hidden in shipped builds**~~ (2026-08-22, ADR 031) — **introduced at 2.4.0**
  (2026-08-31, ADR 064): `BuildConfig.INTERNET_PLANE` now defaults true in release and staging too, so a
  shipped build seeds the default relay, shows the Profile row and the `relays` route, and lets
  `SettingsStore.spoolEnabled` mean what the user stored. `-PinternetPlane=false` puts a build back in
  the dark state. The user-facing default did **not** move: the plane is visible and switched **off**,
  behind the consent sheet. The three device trials below (group two-island, attachment deferral,
  contact-card intro) were **not** complete at the flip — see ADR 064 for what was, and for the residual
  risk that carries.

- ~~**The commons is built but hidden in shipped builds**~~ **introduced 2026-11-08 for 2.11.0** (ADR 2026-09.wx8e's
  amendment: on in every build, off in the slim APK; the maintainer's call, after 2.11.0-beta.0 carried it). The
  "owed before the flip" items below were still open when it flipped. Was (2026-09-12) —
  `BuildConfig.COMMONS` is true in debug and false in release, `-Pcommons=true` lights it for a maintainer
  build. It gates the `CommonsStore` the DI hands `MeshManager` and `InternetRelayViewModel` (null while
  dark: no room in the scope table, no subscription, no post, no member sweep, no Join / Leave line on the
  relay row) and the room's notification channel. The code is **not** stripped (R8 prunes the
  `if (COMMONS)` branches), and DB v13's three tables ship empty. **To introduce it:** flip the release
  default in `app/build.gradle.kts`, the way ADR 064 / ADR 2026-09.6gtm did for the two planes. The follow-ons
  the ADR listed are **built** (2026-10-22, ADR 2026-10.xhfr): reactions in the room, keyed attachments through
  the scope alone, a room details screen with its members, and a rotated-invite notice; ~~deep-linked invites~~
  were **done 2026-09-14** (ADR 2026-09.tmbq / `docs/RELAY_INVITE.md`). Owed before the flip: the device trial
  ADR 2026-10.xhfr names (attachments, reactions, a rotated invite) together with the relay-invite trial ADR
  2026-09.tmbq still owes, and on the daemon side `knit-spool commons-invite` printing the `getknit.app/r` link
  (spec SHOULD) and its `SpecVectorTest` pinning the §13 commons derivation rows. Still not covered: typing
  (no cast lane outside a DM scope) and carrying posts over the radios.
- **The spool plane beyond the spec** — everything that makes the protocol run, in order: ~~the
  `knit-spool` reference daemon + conformance suite~~ (**done 2026-08-16** in the `knit-spool`
  repo — full v1 daemon with SQLite persistence, rate limits, watermark, ops surface, plus the
  22-check TAP conformance CLI; its implementation pass fed eight semantic clarifications back
  into `docs/SPOOL_PROTOCOL.md` §6.2/§6.4/§7.1/§7.2/§12, no wire or vector change — ADR 019
  amendment); ~~the client `ScopeSync` plane~~ (**MVP done 2026-08-16**, `mesh/spool/` — DM scopes
  only, off by default, OkHttp behind the `SpoolLink` seam, the §9.1 heal loop, §9.3 quarantine,
  §9.4 bridge into `handleInbound`, metrics + Diagnostics rows + the `…debug.SPOOL` bridge action;
  ADR 019's M3 amendment records the four shape decisions). **What the client plane still
  owes**, roughly in order:
  - **the scope-config ctl** — ~~on the wire~~ (**done 2026-10-23**, ADR 2026-10.8kfx's first phase:
    `CTL_SCOPE_CONFIG = 7` / `MessageContent.sc` / `ScopeConfigPayload`, decoded in both forms and
    stored per issuer by `ScopeConfigRepository` under `ScopeConfigPolicy`'s LWW on `(version, issuer)`,
    DB v24, golden vectors and a `docs/WIRE_COMPAT.md` precedent); ~~issuing it and placing scopes by it~~
    (**done 2026-10-23**, ADR 2026-10.8kfx: homes, the directory behind `BuildConfig.SPOOL_DIRECTORY`, the union rule
    in `ScopeSpools`, `ScopeConfigIssuer`). **Still owed:** mailbox connections and casts on the callee's home, the
    relay-list rework that retires the seeded `public-1`, a pair scope reading a card's `sp[0]`, and bounds read from
    the config; all wait until a `public-2` is in sight.
  - ~~a spool-list editor~~ (**done 2026-08-16** — `ui/relay/InternetRelayScreen`, route `relays`,
    reached from a Profile summary row. **The switch is un-gated**: `BuildConfig.DEBUG` is gone from
    `ProfileScreen`, because the hard prerequisite is now met — a release user can edit or remove the
    seeded default. Ships with it: a one-time consent sheet (`SettingsStore.spoolConsented` /
    `acceptSpoolConsent`, which records consent and enables in one write), per-relay health rows off
    `SpoolStatus`, and the shared `SpoolUrl` validator so the editor refuses at entry exactly what
    `OkHttpSpoolDialer` refuses at dial time. ADR 019's M6 amendment records the UX rules.)
  - ~~a switch per relay~~ (**done 2026-08-30** — ADR 063. `SettingsStore.spool_urls_disabled` holds
    the parked subset, and the composed `activeSpoolUrls` is the single seam every consumer reads,
    the way `spoolEnabled` already gated the plane. No wire, DB or protocol change.)
  - ~~a validated-Internet `ConnectivityManager` seam~~ (**shipped 2026-09-03** as `net/InternetGate`
    for link previews, ADR 2026-09.n752 — `ACCESS_NETWORK_STATE` is declared and `rules/mesh.md` names
    the second `ConnectivityManager` user; **`ScopeSync` does not consume it yet** and still reconnects
    on backoff, so wiring the plane onto the gate is the remaining half); the Tor SOCKS toggle (the
    preview fetcher's `OkHttpPreviewFetcher.bound` is the second place a proxy would go);
    per-**conversation** opt-out (deliberately **not** built — which
    conversations ride the plane is all-or-nothing by product decision, 2026-08-16, and the consent
    sheet says so. Note the axis: ADR 063 ships a per-**relay** switch, which chooses *which third
    party* carries, not *which conversations* do — that decision is untouched).
  ~~Then: group scopes~~ (**done 2026-08-16** — the `GroupKeyPayload.gr` wire field, `group_roots`
  at DB v3, `GroupRootPolicy`/`GroupRootStore`, group scopes in `ScopeRegistry`/`ScopeFrames`, and
  the mint/gossip/adopt/re-mint wiring in `MeshManager`/`InboundPipeline`. The spec's §3.2 was
  amended in the same pass: **any member** may mint version 1, damped by preferred-minter-plus-grace
  rather than restricted to the creator — ADR 019's M4 amendment records why, plus the two mandatory
  adoption bounds and the never-rate-limit-adoption rule). Still owed on the group half: nothing
  structural, but it has **not been exercised on devices** — the lab bridge trial (two islands, one
  real spool, a departure rotating the scope) is the outstanding verification.
  ~~Then: sealed attachments over spools~~ (**done 2026-08-16** — spec §4.5/§6.5/§7.3/§9.5, the
  `ScopeCrypto` chunk seal + keyed `aid`, `mesh/spool/ScopeAttachments`, five records, and the
  attachment pass in `ScopeSync`; `knit-spool` gained both stores, the server handlers and four
  conformance checks. **No mesh wire change, no capability bit, no DB migration** — the cleartext
  `ChatContent.attachmentHash` of the DB v19 precedent is the whole reference a
  fetcher needs — the mime rode alongside it until ADR 035 withdrew it, and the fetcher now resolves the
  type from its own decrypted row. ADR 019's M5 amendment records the five shape decisions). Still owed on the
  attachment half: **persisted partial downloads** (they are in memory today, so a process death
  mid-transfer refetches — the upload half already resumes off the spool's bitmap), and the same
  two-island device trial the group half is waiting on. **Lab (2026-09-14):** `InternetPlaneLabTest` pins the
  two-island group with a departure (the scope *rotation* waits on the six-hour mint grace, a clock-tier
  scenario), ADR 032's receive-only DM scope, the §9.3 quarantine, a relay dropping every socket and ADR 020
  over the relay; a group *founded* while a member is relay-only never delivered its roster to them (root
  adoption needs the row, the roster rides the scope the root derives) — **fixed 2026-09-18** (work item
  #47, ADR 2026-09.mjaj): the seed carries the founding roster (`GroupKeyPayload.group`, spec C-3.2-16),
  the member pins the group from it through `reconcileGroup`, and the scenario is un-ignored and is the
  acceptance test. **Device-verified the same day** (Pixel 9 → Moto G with Bluetooth off over the public
  relay, Pixel 3 by radio): pinned from the root gossip, message across in 26 s, receipt back over the relay.

- **Attachment uploads are deferred while the radios carry them, SHIPPED 2026-08-17** (ADR 021,
  `mesh/spool/AttachmentDeferPolicy`, spec §9.5's MAY + §10): an attachment a short-range radio already
  carried between this DM's two members waits while that peer is still on `MeshTransport.reachable`, so
  a photo that already crossed a radio link is not copied to a relay as well. Deliberately **attachments
  only** — gating frames would make the scope digest a function of local mesh state and it would never
  converge again — and deliberately a **delay, not a veto**: it re-opens on the sighting expiring and
  ends 2 h before the frame leaves custody. Groups never defer (the sealed group tick flips on the first
  member's receipt). Counted as `spoolAttachDeferred` in Diagnostics and the `SPOOL` bridge.
  **The lab ran the owed trial on 2026-09-14 and it failed, twice over; both halves fixed 2026-09-15**
  (issue #46, ADR 2026-09.p7j8). The *sender* was judged in the round `onCustodyChanged` woke — the send
  itself — when the recipient's ack could not yet exist, so the chunk went up and the counter stayed at
  zero; `ACK_GRACE_MS` (60 s, on the frame's own age) now separates "not yet" from "never". The
  *recipient* then re-uploaded the photo BLE had just handed it, because the evidence was sender-shaped
  only; `attachmentCarriedByRadio` now reads the one fact from either end. `InternetPlaneLabTest`'s
  deferral scenario is un-ignored and is the acceptance test. Still owed: the same two-island trial on
  hardware — send a photo co-located (expect the deferred counter climbing and no `aput`), separate the
  devices, expect the upload within one 60 s heal round of the sighting lapsing.
  **A DM photo its recipient provably holds never goes up, BUILT 2026-10-17** (ADR 2026-10.vy27, spec C-9.5-6's
  exception and C-9.5-8's proof of bytes, DB v22 `attachment_holders`): the recipient's own hash-checked radio
  arrival, or its `blobhave` answer to the sender over a live short-range link, settles the photo for good — no
  upload after the peers part or at last call. An ack alone still only defers. Counted as `spoolAttachProved`. That
  supersedes the trial above: co-located, expect `spoolAttachProved` and no `aput` even after separating; with
  Bluetooth off during the send, expect the upload at once.

- **Sealed profile updates SHIPPED 2026-08-16** (ADR 020, was never a roadmap item — the gap surfaced in
  field testing after M5): `CTL_PROFILE = 8` carries name/status/avatar to established contacts inside v2
  chat, so profile changes now cross the Internet plane and stay off the cleartext plane for
  ratchet-capable peers. Avatars ride the carrying frame's cleartext `attachmentHash` (the DB v19
  precedent), and group photos needed no wire change since `groupupdate` was already scope-carried. The
  cleartext `profile` frame keeps first contact permanently — it is self-certifying and cannot be
  encrypted — so ADR 018's "last cleartext flooded metadata" goal is advanced, not finished.

- **Contacts at a distance SHIPPED 2026-08-25** (ADR 042, `docs/CONTACT_CARD.md`): a signed contact
  link (share/copy on the Verify screen; import by tapping it, sharing it to Knit, or pasting it on the
  Add-by-link screen), the `CTL_PROFILE` intro driven by `IntroSync`, and the identity-derived **pair
  scope** (spec §3.5) so a pair that has only exchanged cards meets at a spool before a session exists.
  **Still owed:** the two-device trial (both import, out of radio range, one shared spool — expect
  `introsSent ≥ 1` both sides within ~2 heal rounds, `confirmed: true` in `…debug.RATCHET`, the same DM
  scope id in `…debug.SPOOL`, the pair scope gone ≤ 48 h later; then the LoRa variant — everything but the
  48 h expiry is pinned in the lab by `InternetPlaneLabTest.twoCardHoldersMeetAtThePairScopeWithNoRadio`), the
  `getknit.app` assetlinks + `/c` landing page (out of repo — until then Android 12+ opens the https link
  in the browser; `knit://` and share-to-Knit work regardless). **One-sided adds within radio reach SHIPPED
  2026-11** (ADR 2026-11.sc3w, paired with knit-ios): an add (link or scan) marks its intro
  `contactRequest`, the other phone answers only once it has added the adder back, and shows "added you" in
  Message Requests with Add / Block / Dismiss. **Still owed:** a first-contact device trial on two fresh
  identities (no lab Pixel may be wiped, so it needs a spare or an emulator pair). **Deferred, by design:** the
  **one-sided invite at a distance** (phase 2: a *profile-only* token-derived rendezvous — needs per-token caps,
  revoke, expiry, and the "other link holders can see who requested" caveat; the request inbox it needed now
  exists), an **expiry for a pending intro** the peer never accepts (it holds a slot and, on Android, the pair
  scope until eight newer adds evict it), and gating the one recovery path that still answers an unaccepted
  sender (tracked privately); a **prekey in the
  card** gated on `iat < 7 d` (seal at import, reach a LoRa listen-only peer; a stale prekey wedges
  silently at `EPOCH_GONE`); **node-id-only import** over the radios via `KeyExchange.want`; **session
  recovery over the pair scope** for existing contacts (needs a probing strategy — no `unsub` record,
  `maxScopes` pressure); a chat-thread intro notice (the profile status line covers it; the pair scope
  already reads as relay-covered).

- **Same-name disambiguation follow-ups** (ADR 058 shipped the `Name (Alias)` label, 2026-08-28; ADR
  2026-09.wuqj made the alias a 24-bit digest token that grows when matched, 2026-09-03): an
  **impersonation warning** when a non-contact adopts a contact's or your own name (the label makes it
  visible; nothing yet says so); **tinting the tokens past the first** in `PeerNameText`, so a label that
  grew because an alias was matched looks different from one that merely carries its alias; and resolving
  `ReplyRef.authorId` through the directory instead of rendering the sender's snapshot. Last-seen pruning
  shipped as ADR 2026-10.k8ge (2026-10-04: a stranger quiet for a week gives way, contacts never go stale).
  The node-id-derived avatar hue shipped as ADR 2026-09.j8c7 (2026-09-10), including the Material You
  harmonization.

- **Audio and file moderation** — voice notes (ADR 034) and arbitrary files (ADR 2026-09.qq2r) ship
  **unscreened**: no on-device model classifies speech, nothing at all classifies a PDF or an archive, and
  the app has no cloud option, so `MODERATION_NONE` is the honest verdict and the screening hooks skip both
  by MIME. Mitigated rather than solved: neither is offered in the Nearby room (the one surface
  that floods unencrypted to strangers), app packages are refused on send and archives/executables are
  confirmed before saving, and block-sender plus the ADR 009 request gate are the remedies. The MIME-keyed
  skip itself is no longer a way past the classifier — `ingestFile` sniffs the bytes' own signature and
  routes a real image back through the image pipeline, and the receive side screens every keyed
  attachment's decrypted plaintext MIME-blind.
  If a small on-device speech classifier ever becomes practical, the hook point already exists —
  `InboundPipeline.onObtained` decrypts a landed attachment and is where the waveform derivation runs, so a
  verdict would cache under the same content hash the image path uses and the bubble's tap-to-reveal
  collapse would need no new UI. Gap recorded in `docs/CONTENT_MODERATION.md` §7.

- **Voice notes and files in the Nearby room** — deliberately not built, for the reason above. Reversing it
  is one flag each (`MessageInput`'s `voiceEnabled` / `fileEnabled`) plus the receiver's
  `RoomAttachments.admits` (ADR 2026-10.79j9), which drops either kind from a room row today, and neither
  should be reversed without an answer to "what screens it". The room is the *only* thing that hides the file item: gating its
  visibility on the recipient's `CAP_FILES` was tried and reverted, because the bit arrives with the peer's
  next profile frame and until then the feature was indistinguishable from unbuilt (ADR 2026-09.qq2r).
  Capability belongs on the send, where it can explain itself. Two other things now rest on the room carrying only images:
  `MeshBlobStore.saveIncoming`'s screening skip, and `docs/NEXT_WIRE_BREAK.md`'s first parked item.

- **File attachment previews** — files ship with a typed icon, a name and a size, no thumbnail
  (ADR 2026-09.qq2r). The two cheap wins were left on the table deliberately: **video/audio poster frames**
  need only `MediaMetadataRetriever` over the existing `ByteArrayMediaSource` (already in the tree from the
  voice-note work — no disk, no new dependency), while a **PDF first page** needs `PdfRenderer`, which
  demands a *seekable* file descriptor and so needs `StorageManager.openProxyFileDescriptor` to stay off
  disk under ADR 029. `FileAttachmentBubble` is the one place to change; the row shape already reserves the
  slot.

- **Opening a received file in another app** — not built. It needs a content provider whose `openFile`
  serves decrypted bytes (the same proxy-descriptor machinery a PDF preview wants), because ADR 029's
  invariant forbids the plaintext staging file the obvious `FileProvider` route would need. Saving through
  the storage picker is the only exit today. **Before building it:** the provider must never expose an
  install-capable grant for a package, or the platform's unknown-sources gate stops being the last word. Knit's own
  peer update (ADR 2026-11.29m7) is no exception to this: it installs from private staging through a session and
  never goes through a provider.

- **"Media, links and files": what the first cut left out** — the screen (ADR 2026-11.dgvf) lists a thread's
  mesh attachments and links, one tab's read at a time. Not built: **Direct Send transfers** in the Files tab (they
  are `KIND_FILE_TRANSFER` rows whose bytes sit in Downloads, opened from their card; a received Done record could
  list beside the files and open its `savedUri`); **shared locations** (a `geo:` line in the body, which no column
  marks, so a Locations tab needs a body prefilter like the Links tab's); **swiping between pictures** in the viewer
  (a pager over the Media tab's window); and **selecting several** to delete for this phone or share. A row past
  `ChatWindow.MAX` of its kind is not listed, as the chat's window does not reach it either.

- **BLE promotion gate on A2DP audio** — the adaptive scan throttle now drops the **scan** to its floor
  while streaming (`ScanDemandPolicy` / the demand-gated `scanLoop`), but **connects** are still not gated
  on `contended` (it remains diagnostic-only for the connect path). **Note before building it:** since
  ADR 034, *playing a voice note* also trips `AudioManager.isMusicActive`, so `contended` now goes true for
  a few seconds of local speaker playback that contends for nothing. Harmless while the flag is
  instrumentation-only; gating connects on it as-is would stall the mesh every time someone listens to a
  message. The gate needs to distinguish a real A2DP route from any active stream.
- **Finding iPhones over GATT (A3): the release flag** — BUILT 2026-09-29 (ADR 2026-09.kwq2, companion change A3,
  #101): the presence scan matches the `0xFE30` UUID, reads a foreground iPhone's GATT payload, dials it when our id
  is larger, and advertises `FLAG_DIALS_GATT_PEERS`. ON in a shipped artifact since 2026-10-08 (`BuildConfig.BLE_GATT_PEERS`), flipped ahead of the device trial, which
  is still owed: the gate against knit-peer's `ios` profile on a Pixel 7 and the Moto G
  in both id orders, then the iPhone 12 checks in both orders, recording first-link times in the iPhone-below order
  (revisit a scan-tier-following flag only if they miss MVP item 2).
- **BLE side channel: the release flag** — the carrier is BUILT (2026-09-16, ADR 2026-09.sjaa;
  knit/knit-next#13) and device-trialled on three lab phones (2026-09-17: every controller 1650-B extended
  advertising, 20/20 and 12/12 pages caught screen-on, 11/12 screen-off, the #13 case delivering the
  bystander's posts off a page while the sender's link copies lagged, no link slowdown from airing pages —
  numbers in the ADR). ON in a shipped artifact since 2026-10-08 (`BuildConfig.BLE_SIDE_PLANE`), flipped ahead of
  what is still owed: one night's battery on a settled clique against the dark build, and a sighted-but-unlinked peer
  (this lab links everyone — needs a link budget saturated or a phone in connect backoff). Trial knobs
  deferred with it: a third slot (two saturate at one part per 6 s), a shorter dwell for screen-on rooms,
  2M secondary PHY, hold-until-echoed dwell, DM-form frames on a page (issue scope: DMs stay on L2CAP).
- **BLE Coded PHY: the release flag** — BUILT 2026-10-01 on `feat/ble-coded-phy` (ADR 2026-10.yvn6, getknit/knit#29):
  a second presence set on Coded, an all-PHY presence scan, per-link 1M ↔ Coded S=8 steps on link RSSI. ON in a
  shipped artifact since 2026-10-08 (`BuildConfig.BLE_CODED_PHY`, mode AUTO), flipped ahead of what is still owed: a walk-apart field trial (link-drop
  distance under off, auto and coded), the OFF-vs-AUTO 1M-sighting rate, chat latency behind a blob on a CODED link,
  and a battery night against OFF. iOS has no Coded PHY; 2M up-shift and PHY-aware blob scheduling are deferred.
  The 2026-10-20 amendment (weak 1M hits no longer reset the Coded-only clock, `PhyTuning.oneMWeakDbm`; a cold far
  sighting starts a bounded hunt or fast Coded advert, `ColdSightings`) is BUILT, uncommitted, and owes its walk trial:
  an A/B of `…debug.PHY --ez coldHunt false --ei oneMWeak -200` against the defaults from a start apart, a one-way leg,
  a bench check that phones a metre apart still open on 1M, and 30 min beside a peer parked just under the floor.
- **Bluetooth link boost: the release flag, screen-off feeds, iPhone links** — BUILT 2026-10-06 on
  `fix/ble-link-boost-120` (ADR 2026-10.2da4, #120): while a file moves either way, a side whose screen is on asks for
  `CONNECTION_PRIORITY_HIGH` (and the MTU once), and the 1M/2M budget rises to 18 KiB/s (12 past four LE connections)
  while every feeding link reported ≤ 15 ms.
  ON in a shipped artifact since 2026-10-08 (`BuildConfig.BLE_LINK_BOOST`), flipped ahead of the ADR's device trial:
  single links, P3 both ways, fan-out, concurrent receive, a phone holding more LE links (it sets the shipped budget),
  Wi-Fi Aware on, the Moto, screen-off, a mixed build. Deferred: a file between two dark phones (the linger's wait
  cannot wake the CPU, and an alarm costs more than it saves), iPhone links (the doorbell's BALANCED owns them; the port would need
  its own ask), and a 2M step (≈10% with HIGH).
- **Bluetooth feed window: the release flag** — BUILT 2026-10-07 on `feat/ble-feed-window` (ADR 2026-10.5buf, nsr7's
  phase 2): a 1M/2M file to a reporting Android peer is clocked by its `blobprog` reports, about 500 ms queued ahead of
  the measured drain, instead of the 8jwn/2da4 budgets. ON in a shipped artifact since 2026-10-08 (`BuildConfig.BLE_FEED_WINDOW`),
  flipped ahead of its device A/B (v2.8.0, today's caps with the boost off, the window with the boost off
  and on; texts behind a photo; the burst, mixed-switch and dark-receiver cells). **It ships on in the same release as
  nsr7's `blobprog`, never after it**: a release reporting every 2 s would leave its installs feeding in fits to every
  later windowed sender. The window covers Coded too (5buf's amendment of 2026-10-08 (2)). Deferred: the window on iPhone links (the port must report).
- **Blob holder query: the release flag, the iOS responder, partial fetch** — BUILT 2026-10-05 on `feat/blob-have`
  (ADR 2026-10.6e5t): a `blobhave` query to every neighbour whose link carries `CAP_BLOB_HAVE`, the best holder by
  plane and load asked alone, confirm then fall back, f7gg's round for the rest. Every build answers; asking is
  ON in a shipped artifact since 2026-10-08 (`BuildConfig.BLOB_QUERY`), flipped ahead of a device trial: the #136
  trial's S1–S4 again (S3 should take the holding hop at once), two holders on different links, the iPhone and Moto
  asked blind, and a holder walking away mid-fetch. The 2026-10-05 trial (P3/P8/P9) passed those it could stage
  and set `QUERY_WAIT_MS` to 5 s; its pull-through recheck and dead-cycle backoff are in, and still owed are the
  two-holder choice on radios, the iPhone and Moto asked blind, the 50-blob batch, a battery night, and the
  link-down step (a want whose fetch peer left waits for the tick or a link-up). The iOS port owes the responder (and then its own asker) as a companion change. Partial fetch is designed
  for, not built: `PARTIAL` + `held` reserved in the answer, and it needs `BlobReqContent.end`, a `.part` serve and a
  `FileHeaderWire` partial marker. Querying unlinked Wi-Fi Aware peers over the message plane is deferred too.
- **Giving up on an attachment nobody can bring** (#195, ADR 2026-10.2drc). A received attachment whose bytes never
  arrive stays wanted for as long as its row lives. Since #195 a DM's row past its frame's custody window asks nobody
  to pull it through, and a want dead for a day, or past its deadline, is queried a few times a day, so the cost is bounded. The want itself never ends. Ending it means a verdict on the row (a column and its migration), a bubble that
  says the picture was lost, and a rule for bytes that turn up later: deferred until a user asks for it.
- **The pull budget on iOS** (ADR 2026-10.2drc). The iOS port asks with no `pull` / `until` and echoes without bound.
  Its companion owes the two fields, the absent-is-1 and `pull = 0` rules, a hop less on its echoes, the refresh rule,
  the deadline and the two vectors. Until then an iPhone and one of Android's fetch-only wants keep each other going
  with no root; Android caps its own half at one TTL per want (`PullBudgetLabTest`'s iOS-rules case).
- **Frame compaction: what round 2 (ADR 060, the `0x05` transcoder) left** — round 1 (ADR 059, crypto v3)
  and round 2 (ADR 060: a schema-aware re-encoding of `signed` the receiver rebuilds byte-exact before
  verifying) both landed 2026-08-29; measured after: signed v3 ✓✓ tick **221 B, one packet at 228/231/255**,
  unsigned tick 157, sealed reaction 229 with 👍 (one at 231/255; 261 with the longest RGI emoji sequence and
  290 at the `TextLimits.REACTION` cap — two packets on every plane, never three), 40-char DM 244 (one NAN message, two LoRa
  packets), 100-char DM 304 (two — the structural floor, sig 64 + ids 48 + ek 32 + ct 124), profile 352
  (3 → 2 parts at 228), 12-ack tick 409 (3 → 2). Still owed: **(a) the LoRa gate — RETIRED as a release
  blocker 2026-09-06 (ADR 2026-09.6gtm)**, because the plane shipped `0x05`-only: a dark build never joined
  the plane, so every release that can hear a LoRa frame is 2.5.0 or newer and speaks the transcoded form,
  and there is no older population to fall back for. The gate's design — "every peer heard on the plane
  within the 45-min linger advertised `CAP_FRAME_TRANSCODE` through the profile frame it beacons here,
  newest-`sentAt`-wins, closed when no one is heard" (~20 lines in
  `LoraMeshTransport.onFramePacket`/`recomputeReachable`/`encodeOrNull`), or a capability byte on a new
  `LoraCtl` kind — is what a *future* tag change needs; residuals then: an unheard far-pocket old build on a
  rebroadcasting channel, a downgraded peer until its older profile arrives. Building it now would only
  re-open the budget below. (The second flag-day this gate briefly owned —
  the `meshpost` custodial type, ADR 2026-09.cf7a — was withdrawn before shipping by ADR 2026-09.26q3; the
  Meshtastic room no longer puts anything on Knit's mesh.) The gate also owns a budget: `LoraSizeHint`'s
  `DM_BODY_BYTES` (320) is honest only in the `0x05` form — a budget DM carrying its four inline acks is 596 B
  against the 681-B ceiling there, but **675–683 B untranscoded** — so anything that ever falls back to `0x03`
  for an ungated peer must drop that budget ~20 B or accept a `loraTooBig` on a tenth of the DMs the composer
  just promised would fit (`CoordinationPlaneSizeBudgetTest` pins both budget tests on the transcoded form for
  exactly that reason); **(b) the compact group form as a new envelope version** (derived nonce + labeled plaintext
  for `g`, roster-gated on every member's pinned capability; ~12 + 20–40 B a post,
  no packet-count change on its own — v3 is the DM form by executable rule, ADR 059 amendment; it takes the next free
  version, not v4, which is the post-quantum init form since ADR 2026-11.d97g); **(c)** seed
  `profileVersion` from the wall clock on first run, so a reinstalled peer's stale `CAP_CRYPTO_V3` /
  `CAP_RATCHET` pin is cleared by its next profile rather than by its edit count climbing back; **(d)** re-tune
  `INLINE_ACK_BYTES` (23) for the 17-B compact ack; **(e)** `docs/NEXT_WIRE_BREAK.md` item 8 — make the
  transcoder's layout the canonical signed form at the break, reclaiming what a re-encode cannot (the 7-B
  nonce from the stored form, the text ids inside sealed payloads, the millisecond clock). Rejected on
  measurement, don't retry: `ek` elision (ratchet advance rule 2 rekeys on every conversational turnaround),
  any further dictionary work (`DICT_V2` bought 16 B on the profile, zero margin), dropping the signature on
  *flooded* frames (custody and relays verify `senderId`), and a typed `@CborLabel` mirror for the transcoder
  (it could not pass unknown fields through, and `fastFanout` re-fans frames other builds originated).
  <!-- doc-lint: allow LoraCtl — the retired OFFER codec, named as history -->
- **Crypto hardening that is policy, not scheme** (from the 2026-08-29 pre-release review of v3, ADR 059
  amendment) — neither needs a version number, so neither rode v3: (1) mark a frame *seen* only after it
  verifies — today a forged frame carrying a real id shadows the genuine one for the SeenSet window (10 min,
  every frame type, pre-existing); (2) shorten the DM epoch cadence (`RatchetEngine.MAX_EPOCH_AGE_MS` = 24 h
  bounds post-compromise recovery to a day; `ek` already rides every frame, so a shorter cadence costs
  nothing on the wire — check the epoch-row/TTL budget first). Rejected outright for the mesh: key-committing
  AEAD, header encryption, length padding (label 12 exists if ever wanted), tag truncation. Post-quantum KEM
  material was on this list until ADR 2026-11.d97g: it no longer costs LoRa packets (no DM-form frame airs there),
  and Phase 1a and 1e are built (above).
- **True DM routing** — DMs still flood; only the addressed recipient delivers/acks. Store-and-forward now
  *carries* undelivered DMs (`context/store-and-forward.md`), but there is still no routing table.
- **Group key-gap retransmit (v1-fallback residual only)** — the group ratchet's outbox +
  key-request loop subsumed this for ratchet-capable groups (docs/GROUP_FORWARD_SECRECY.md §7); the
  original gap — a member whose key arrives later never gets a re-seal — persists only for groups
  still pinned at v1 by a pre-ratchet member, and shrinks as capability floods.
- **E2E hardening (what remains)** — encrypting the broadcast room (its fate is a deliberate
  separate decision — an Internet-wide plaintext room is a different product question), and the
  **attachment MIME on the blob transfer**. The flooded-frame half shipped 2026-08-23 (ADR 035: a sealed
  frame names the ciphertext hash and nothing else, so a relay or carrier no longer learns photo-vs-voice
  from the frame). The residual is `LinkFraming.FileHeaderWire.mime`: `BlobExchange.onRequest` serves a
  blob to **any** neighbour that asks, so a carrier that actually pulls the bytes still learns the type.
  **Before building it:** `mime` is a required non-null `String` under `encodeDefaults = true` and
  `decodeFileHeader` returning null makes `FileIntake` skip the whole file, so *omitting* it hard-breaks blob transfer
  against deployed builds — substitute a constant instead (`image/jpeg` is already the universal fallback
  at `ScopeSync.FALLBACK_MIME`, `MeshBlobStore.fileFor` and `AVATAR_MIME`, so old builds degrade by
  nothing). Do **not** gate it on a capability bit: `Protocol.capabilities` is unauthenticated advert data,
  so gating a privacy control on the carrier's own claim hands the adversary the off switch. The knock-on
  this used to carry is **already closed**: knit/knit-next#30 (fixed 2026-08-23) moved
  `MeshBlobStore.saveIncoming`'s screening skip off the header entirely — it reads
  `messages.attachmentMimeForHash` plus `attachmentKeyForHash`, and `BlobExchange.onReceived` now re-serves
  the stored mime rather than the wire's — so substituting a constant here can no longer weaken screening.
  Receipts and reactions shipped sealed 2026-08-15 as v2 ctl frames (ADR 018,
  docs/ENCRYPTED_RECEIPTS_REACTIONS.md — DM vaccine-purge retired for the sealed era; the residual is
  the cleartext fallback toward pre-ratchet peers, counted by `receiptsSealedFallback`/
  `reactionsSealedFallback`). Group delivery ticks escalate into custody since 2026-08-22 (ADR 033 —
  batched `MessageContent.acks` toward an absent capable author; the residual is the
  never-escalating cleartext/broadcast tick, by design). (Group forward secrecy shipped as the v2 group form — the sender-key
  ratchet over the pairwise sessions, ADR 017, docs/GROUP_FORWARD_SECRECY.md; it also supplies the
  per-sender `epochSeal` export reserved for the spool plane's `sealv = 2` extension; the shared
  group root is now specified by `docs/SPOOL_PROTOCOL.md` §3.2, client machinery deferred with the
  group-scope milestone above.) See `context/e2e-encryption.md`.
- **Compose test rules on the `junit4.v2` API** — `createComposeRule()` / `createEmptyComposeRule()` are
  deprecated as of Compose UI 1.12 in favour of `androidx.compose.ui.test.junit4.v2`, and the ~20 call sites
  (every `*ScreenContentTest` plus `SeededUiTest`) carry a `@Suppress("DEPRECATION")` pointing here. Not a
  rename: the v2 rules run composition on a `StandardTestDispatcher` instead of `UnconfinedTestDispatcher`,
  so work that used to run eagerly inside `setContent` now queues, and any test that asserts without an
  explicit sync can start failing. Do it as its own change — migrate one Robolectric screen test, run the
  suite, then the rest — not as a side effect of a dependency bump.
