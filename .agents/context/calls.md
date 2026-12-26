# Voice calls — which decision governs which symbol

The symbol → ADR routing for live calls, mesh (walkie) calls, speech-to-text and the TURN/STUN and spool-ticket
machinery they lean on: `call/`, `ui/call/`, `di/CallWiring`, `app/src/calls/`, `app/src/liveCalls/`, `app/src/stt/`
and the call flags. The mechanism lives in `docs/VOICE_CALLS.md`.

Each entry names the symbols that trigger it and the ADRs to read (`.agents/memory/decisions.md` maps an id to its
file, amendments included). An entry is an index into its ADRs, not a substitute: where they disagree, the ADR wins
and the entry is fixed. `grep` this file for every symbol you touch; `AGENTS.md` routes here instead of carrying these
lines.

## Entries

- **When touching `call/`, `MessageContent.CTL_CALL` / `cl`, `CallPayload`, `Protocol.CAP_CALL`,
  `MeshManager.extraCapabilities`, the spool's `turnreq`/`turncred` (`SpoolConnection.turnCredential`,
  `ScopeSync.turnCredentials`), `di/CallWiring`, `data/settings/CallTombStore`, `SettingsStore.callsRelayAll`,
  `ui/call/`, `app/src/calls/`, `app/src/liveCalls/`, `app/src/stt/`, `di/AnywhereWiring` or the `liveCalls` /
  `meshCalls` / `stt` / `knitAnywhere` flags in `app/build.gradle.kts`:** READ `docs/VOICE_CALLS.md`, ADR 2026-10.3tee
  (its 2026-10-07 amendment is this branch's minimal build; its 2026-10-14 one is the first flag) and ADR 2026-10.swvp
  (the four flags; its 2026-10-22 amendment ships three, its 2026-11-08 one speech). Behind four flags, each overridden
  by its own `-P` (`-Pcalls=` sets both call kinds): live calls, mesh calls and Knit Anywhere are on in every build since
  2.10.0-beta.0, speech since 2.11.0, and the slim APK turns all four off. Each is read once in `di/`: `LIVE_CALLS_WIRED` (`BuildConfig.LIVE_CALLS`),
  `WALKIE_WIRED` (`BuildConfig.MESH_CALLS`), `STT_WIRED` (`BuildConfig.STT`, only with a call kind) and
  `ANYWHERE_WIRED` (`BuildConfig.KNIT_ANYWHERE`); `CALLS_WIRED` is either call kind. WebRTC, core-telecom and Moonshine
  are `compileOnly`; a build packages WebRTC and `app/src/liveCalls/keepRules` only with live calls, core-telecom and
  `app/src/calls/AndroidManifest.xml` with either kind, and Moonshine with `app/src/stt/` only with speech — so release
  ships WebRTC and Moonshine (each a `THIRD-PARTY-NOTICES.md` row) and core-telecom, and the slim APK none of the three. Never make any of the three
  `implementation`: a `-P` that turns a kind off must still drop its library. A kind's or speech's own definitions sit behind its constant in `di/CallWiring` (and every lookup of
  one elsewhere), so R8 drops what a build does not wire; a build without live calls hands `CallManager`
  `CallMedia.None`, which places every call as a walkie and declines a live offer, and `CAP_CALL` means "takes a live
  call".
  The Calls screen's "Take live calls" / "Take mesh calls" (`data/settings/IncomingCallStore`, `CallManager`'s
  `takesIncoming`) answer a switched-off kind `DECLINE rsn=timeout` — the caller's "No answer" — without ringing, busy
  or not; a blocked contact's offer never reaches the manager, since every DM of theirs drops before decrypt (ADR
  2026-10.fcrd).
  **Before touching `call/WalkieRoute`, `CallDirect.canOffer`, `CallManager`'s `networked` / `noLivePath` /
  `asWalkieInstead` (`Live.walkieInstead`) or `AndroidInternetGate.hasAnyNetwork`:** READ ADR 2026-11.mfbq and
  `docs/VOICE_CALLS.md` C-3.3-8/9 and C-3.11-3 — a call from the chat goes live only where this phone has an Internet
  route or a Wi-Fi Direct leg the leg itself would offer (never a copy of its gates); a callee with no network at all and
  no group it could join refuses a live offer `no_route` unrung; and the caller re-places that call as a walkie once.
  `CallManager.onSignal` runs on the inbound path — never make it wait on TURN or the media — and a TURN credential is
  never logged or put in a frame. A call's line in its thread (`data/message/CallRecord`, `MessageEntity.KIND_CALL`,
  `call/CallLog`) is §3.12: a record this phone writes when the call ends, never sent, saved off the inbound path.
  **Before touching `call/SystemCalls` (`SystemCallSync`, `CallControl`), `call/CallAudioRoute` (`CallAudioPolicy`),
  `ui/call/TelecomCalls`, `AudioRouteButton`, `CallAudioPolicy.walkieSpeakerOffer` (the walkie's headset note, C-3.13-15, #362), the call notification's route action, `TalkPlayer`'s usage,
  `TalkRecorder`'s sources or `ui/call/ProximityLock` (`CallAudioPolicy.screenOffNearEar`):** READ ADR 2026-10.wbua
  and `docs/VOICE_CALLS.md` §3.13. Every call, live or walkie, is
  a self-managed Telecom call through core-telecom (packaged only with calls, an RC by a recorded exception in
  `context/toolchain.md`), and Telecom owns its route, mode and focus. Never set a route beside it
  (`setCommunicationDevice`, `startBluetoothSco`, a track's preferred device). A walkie differs only in starting on
  the loudspeaker. The sync follows `CallManager.state` and is never on the inbound path. **Before touching `CallPayload.dw` / `dx` / `ch`, `call/CallDirect`, `DirectCallPath`,
  `CallLane`, `MediaEvent.DirectCandidates`, `ui/call/DirectNetworkDetector`, `transfer/DirectWifiLease` or
  `DirectWifi.join`'s `ipv4`:** READ ADR 2026-10.kxnw and `docs/VOICE_CALLS.md` §3.10 — a call to a mesh neighbour
  rides a Wi-Fi Direct group: the caller offers, the callee says it is joining (and joins while it rings, with an
  IPv4 lease), the caller hosts only then; the group reaches libwebrtc through our own detector as an Ethernet-typed
  network (never `setIncludeWifiDirect`, which leaks a P2P channel), and a sealed lane over it carries every signal
  beside the mesh, since Wi-Fi Aware is paused while the group is up. Relay-only goes direct nowhere. The callee's
  "joining" carries `ch`, where it can join (`CallDirect.clientChannels`), and the caller hosts there (ADR
  2026-11.8zm5): a group on a DFS channel the callee cannot use is never found.
  **Before touching `SpoolEnt` / `SpoolTicket`, `mesh/spool/SpoolTickets`, `SpoolConnection.present` /
  `ticketState` / `ticketedTurn`, the order in `ScopeSync.turnCredentials`, `stunUrls`, `TurnSource.stunUrls`,
  `call/StunServers`, the `spool_ticket` settings keys or `…debug.SPOOL --es ticket`:** READ ADR 2026-10.xkp4 and
  `docs/VOICE_CALLS.md` §2.6 (knit-spool ADR 2026-10.bxsg) — a ticket goes once per connection after the hello and
  only to the spool whose host name is its `aud` (a privacy rule), a refusal is a stored verdict, an `ent` spool gets
  no `turnreq` without a TURN-flagged ticket and a ticketed one is asked first, and every call gathers from the
  hellos' STUN under a URL rule narrower than the spec's, because one URL libwebrtc refuses ends the call.
  **Before touching `call/Walkie.kt` (`CallWalkie`, `WalkiePolicy`, `TalkCue`, `TalkWire`, `OpusPackets`, `TalkQueue`), `call/TalkGain`, `CallKind`,
  `CallPayload.MEDIA_WALKIE`, `FrameType.TALK`, `mesh/protocol/TalkSeal`, `MeshManager.sendCallTalk`,
  `InboundPipeline.handleTalk` / `isTalkShape`, `Protocol.CAP_WALKIE`, `call/TalkRoute` (`TalkRoute`, `HeardLedger`),
  `CallPayload.hr`, `mesh/TalkRadioPaths`, `CallManager`'s `fallback` / `walkieOk` /
  `onTalk`, `MeshTransport.sendLive` / `holdLink`, `mesh/wifiaware/NanLinkHold` (the hold in `superviseLink`), `TalkLink`,
  `ui/call/WalkieTalk` / `TalkRecorder` / `TalkPlayer` / `call/TalkCapture` or `BuildConfig.MESH_CALLS`:** READ ADR 2026-10.79yb and
  `docs/VOICE_CALLS.md` §3.11 — a call with no live path is a media-less walkie session whose bursts stream as Opus in
  unsigned, compactly sealed `talk` frames nobody custodies, sealed only under a confirmed session (`confirmedOnly`: never an
  init, classical or post-quantum, on an unsigned frame; amendment 19), sized for Coded PHY (a pin in `TalkSealTest`), so nothing
  lands in the thread; a chunk stays on the radios while `TalkRadioPaths` holds fresh, link-bound evidence of a path,
  and is cast beside them otherwise or while the listener's per-burst reports say they lose it (C-3.11-10, the twelfth
  amendment; never `heardIndirectly`); a contact's direct link takes a chunk as a radio neighbour does, alone and
  uncast, and the call's hold raises one only where the radios have no path (ADR 2026-10.a5yj's walkie amendment,
  `TalkLink.DIRECT_LINK`; `.agents/context/direct-links.md`); a live call drops to one, without a frame, only when both OFFER and ANSWER carried the walkie
  bit (parked since 2026-10-09: `CallManager.dropToWalkie` is off, so a lost live call ends `no_route`); the flag is read once, as `CallWiring.WALKIE_WIRED`, and needs no live calls.
  A burst stops at `MAX_BURST_MS` (30 s) while a receiver takes `MAX_HEARD_BURST_MS` (60 s, an older sender's), and
  ends with a `TalkCue` on the speaker's phone alone — the call screen's haptic on the step from `Talk.Recording` to
  `Talk.Sending`, and at the limit `CallTone.TALK_CAPPED`, played after the recorder stops (79yb's fourteenth amendment).
  Every chunk of a length is one size (`OpusPackets.level` in `TalkChunker`): a codec that ignores constant bitrate runs at
  `WalkiePolicy.VARIABLE_BIT_RATE` and is padded up to it (79yb's amendment 20).
  The platform Opus codec under `TalkRecorder` and `TalkPlayer` is tested on an emulator by `WalkieOpusInstrumentedTest`.
  **Before touching hands-free — `call/Vox.kt` (`VoxGate`, `VoxPolicy`, `VoxSensitivity`, `SpeechFloor`),
  `TalkRecorder.monitor` / `Monitor` / `Burst` / `Take` / `adopt`, `WalkieTalk.setHandsFree` / `handsFree`,
  `Talk.Listening`, `TalkCue.VOX`, `CallPreferenceStore.voxSensitivity` (`calls_vox_sensitivity`), the call screen's
  Hands-free chip, `CallService`'s Mute for an armed walkie or `…debug.CALL --es op vox`:** READ ADR 2026-11.rd8y and
  `docs/VOICE_CALLS.md` C-3.11-11 — armed per call and never carried into the next; an energy gate on the level before
  `TalkGain`, over a tenth-percentile `SpeechFloor` (the gain keeps its quietest-frame floor, so `TalkGainTest` pins
  it), and the gain learns only while a burst is sent or pressed (`VoxGate.steersGain`, wired in `TalkGain.take`): judged after a gain that
  learned from the whole room, the gate grew more sensitive all session; a burst is sent only once it holds 200 ms of speech, so a false
  trigger costs no radio byte; the gate never opens or learns while the peer's burst plays or for 500 ms after; a
  burst at 30 s rolls into the next with no cue; a press takes the armed microphone, or the hands-free burst it lands
  on; nothing on the wire. The recorder's one capture loop owns every encoder and answers other threads at its next
  frame; the walkie's commit runs on that thread and never waits (`tryLock`, `LATER`).
  **Before touching `call/CaptureHealth` (`CaptureProfile`, `CapturePolicy`, `CaptureWatch`), `ui/call/CaptureTap`,
  the audio module in `WebRtcCallMedia`, `call/TalkCapture` or the `call_capture_` keys:** READ ADR 2026-10.kw29 (and
  79yb's thirteenth amendment: the walkie's phone microphone follows the same profile) and `docs/VOICE_CALLS.md`
  C-3.13-12/13 — a generic image (and a phone where a call went silent) records calls from `VOICE_RECOGNITION` with
  WebRTC's own canceller, the module is released once no session or probe holds it (`releaseIdle`, the ADR's 2026-12-05
  amendment: a call that never connected left its recorder running) and built fresh for the next call, never swapped
  under an open one, and the tap watches every 10 ms buffer and moves a call whose path hands it only zeros onto
  its own recorder mid-call.
  **Before touching `call/OverridingTurnSource`, `CustomIce` / `OwnIceServers` / `TurnUrls`, `TurnServer.fromSpool`,
  `call/IceProbe` (`WebRtcCallMedia.probe`), `data/settings/OwnIceStore`, the `calls_stun_` / `calls_turn_` keys or
  `ui/callsettings/`:** READ ADR 2026-10.mr88 and `docs/VOICE_CALLS.md` §3.14 — the person's own STUN and TURN each
  replace the spools' for that kind (an own TURN sends no `turnreq`), a stored value is re-validated on every read, a
  spool's credential passes the same URL and credential check (`TurnServer.fromSpool`: at most eight URLs, dropped
  with none left), the password is never logged, and the Test opens no microphone and never runs under a call. Debug builds only for now (`OWN_ICE_WIRED`, the
  ADR's 2026-10-20 amendment): elsewhere no server row, no Test and no `OverridingTurnSource`.
  **Before touching `call/TurnRanking`, `TurnMeasure`, `StunBinding`, `ui/call/UdpTurnProbe`, `mesh/spool/TurnHosts`,
  `SpoolHello.turnHosts`, `SpoolTurnReq.host`, `ScopeSync.turnCredentialFor` / `onTurnHosts`, `CallManager.oneServer` /
  `afterRefusal`, `MediaEvent.TurnRefused` or `…debug.CALL --es op turnpin`:** READ ADR 2026-10.pfzn and
  `docs/SPOOL_PROTOCOL.md` §7.6's "Several TURN servers" — a call hands libwebrtc one TURN server, the one its spools'
  `turnHosts` rank best by a STUN Binding probe that runs on a network change or a new entry only (never at call time,
  never with no target, no timer); an entry is derived exactly as knit-spool's `TurnUris` derives it; a log names a
  server by its slot, never its host; and a refusal moves a side to the next server only before its OFFER or ANSWER
  leaves, because libwebrtc reads a session's servers once.
  **Before touching casts — `SpoolCast`, `SpoolConnection.castOut` / `canCast` / `ticketedCast`, `ScopeSync.cast` /
  `canCast` / `handleCast`, `ScopeCrypto.sealCast` / `openCast`, `ScopeFrames.castEligible`, `CallPayload.ct` or
  `TalkLink.SPOOL`:** READ `docs/VOICE_CALLS.md` §2.7 and ADR 2026-10.79yb's sixth amendment — a chunk with no mesh path
  is cast through the spools, signed, never stored, never answered and never a request, and on an `ent` spool only
  where one subscriber's cast ticket unlocks the scope.
  **Before touching `call/WalkieTranscript.kt` (`BurstPcm`, `PassGate`, `SpeechStream`, `WalkieTranscriber`, `SttPolicy`),
  `call/CallCaptions.kt` (`CallCaptioner`, `CaptionPolicy`), `WebRtcSession.listen` (the captions' sink), `LiveCaptions`
  and the live call's CC button (`TranscriptStore.liveCaptions`; it and the card show only from `Connected`, `CAPTIONED`),
  `call/WalkieClips.kt` and `WalkieClipFiles` (a debug build's saved bursts, off by default), `call/SttKeytermPolicy.kt` and
  `SttKeytermFeed` (the names the model listens for),
  `call/VoiceNoteTranscript.kt` (`VoiceNoteTranscriber`, `VoiceNoteSpeech`), `VoiceAudio.speechPcm`, `messages.voiceTranscript`
  and the voice bubble's Transcribe (also ADR 2026-10.am8d),
  `call/SttModel.kt` (the pins, `SttModelInstaller`; its `adopt` installs staged files for ADR 2026-11.ejn8), `ui/call/stt/` (`MoonshineSpeech`, `MoonshineRuntime`, `JniMoonshine`,
  `SttModelFiles`, `SttModelStore`,
  `SttDownloadService`), the Calls screen's transcripts section (`data/settings/TranscriptStore`), `TalkPlayer`'s `TalkPcmTap`,
  `WalkieTranscriptCard`, `ModelLoadGuard.STT`, the `moonshineVoice` pin or `scripts/stt-model.py`:** READ ADR
  2026-10.nz3g and `docs/VOICE_CALLS.md` C-3.11-9 and C-3.7-5 — the receiver writes each heard burst, and with CC on a
  live call's peer, out as text while it plays, behind `BuildConfig.STT` (`STT_WIRED`) and never on the wire, the sender's own "You" line in debug builds only (`WALKIE_OWN_LINES`) (a live call's streams
  always split at pauses, stop 8 s behind, and this phone's own voice is never captioned); the model (Moonshine v2 Small Streaming alone, through
  Moonshine's own runtime, called by its `JNI` class alone and taken without its transitive dependencies) is a
  tap-to-download from getknit.app (the walkie card, whose offer can be dismissed for good, or the Calls screen, held
  past a hang-up by a `dataSync` service; the Calls screen's switch turns transcripts off), pinned by size and SHA-256 (never hand-edit the pins: the script derives them),
  fetched with `Network.openConnection` on the gate's network, not okhttp; each burst is one stream fed as the audio
  comes, looked at on `PassGate`'s cadence, one model call at a time, and every stream call holds the lease. A chat voice note
  is written out only on the person's tap, kept on the row, never during a call, and never on the wire (ADR 2026-10.am8d).
  **Before touching the group walkie — `call/GroupWalkie.kt` (`GroupCallManager`, `GroupCallState`, `GroupCallOffer`,
  `GroupCallLeft`, `GroupBeacon`, `GroupJoin`, `SpeakerBursts`), `call/GroupCallAlerts`, `call/GroupCallUpkeep`,
  `ui/call/GroupCallNotices`, `TalkSession` and `WalkieTalk.speaking` / `sendToAll` / `groupPath` / `pathMembers` / `groupLinks` / `linking` (a session holds no link, C-3.15-15) in
  `ui/call/WalkieTalk.kt`, `TalkIn.speaker`, `TranscriptLine.speaker`, `CallManager`'s `busyElsewhere` / `groupAdmit` /
  `onGroupTalk`, `call/ActiveCalls` (`asCallState`), `CallState.group`, `SystemCallRequest.group`, `CallFaces.ofCall` /
  `groupCallTitle`, `ui/call/GroupWalkieEntry`, `CallRecord.group`, `Notifier.notifyGroupCall`, the group chat's Mesh call
  button and card (`ChatViewModel.startMeshCall`'s group branch, `groupCallable`, `groupCall`, `ui/chat/GroupCallCard`,
  `call/GroupCallEpisodes`, `call/GroupCallLog`), the call screen's `ParticipantStrip`, `GroupCallState.connected` / `spoke`, `HeldTime`,
  `Protocol.CAP_GROUP_WALKIE`, `GROUP_WALKIE_WIRED` or `…debug.CALL --es op groupstart|groupjoin|groupleave`:**
  READ ADR 2026-11.ry36 and `docs/VOICE_CALLS.md` §3.15 (C-3.15-1 to C-3.15-19). **Before touching the group call's
  Wi-Fi Direct lane — `call/GroupLane.kt` (`GroupLaneHandle`, `GroupLaneHooks`, `GroupLaneState`, `GroupLaneTicket`),
  `call/GroupLaneLink.kt` (`GroupLaneSecurity`), `call/GroupLaneFrames.kt`, `call/GroupLaneController.kt`
  (`GroupLaneMesh`, `GroupLaneRoute`, `LaneFitness`), `call/GroupBridgePlan.kt`, `mesh/GroupLaneSource.kt`
  (`GroupLanePort`), `MeshManager.groupLane` / `laneDeliver` / `laneCheck` / `laneSign` / `laneVerify` /
  `sendLaneInvite`, `MeshRouter.laneMember` / `bridgeSend` / `markOwn` / `debugDeaf`, `InboundPipeline`'s
  `onGroupFrameTaken` / `onGroupLaneInvite`, `GroupCallState.startedHere`, `BuildConfig.GROUP_LANE` / `GROUP_LANE_WIRED`
  or `…debug.CALL --es op lanedeaf|laneoff`:** READ ADR 2026-12.fc65, C-3.15-16
  to C-3.15-19, and `crypto.md`'s lane invite entry. **Before touching group casts — `call/GroupCastPolicy`,
  `GroupCallManager.castUnlocked` / `castKeySafe`, `GroupTalkKeyPayload.c`, `ScopeSync.canCastGroup` / `castGroup` /
  `groupTalkWanted`, `ScopeFrames.castEligible`'s group arm, `MeshRouter.onRadioAfterCast` / `noteCastFirst` /
  `castWalkieBudget`, the group sends' cast branches in `MeshManager` (`groupCasts`, `groupRadioPath`, `callRadioPaths`), `TalkLinks.groupCasts`, `groupMemberPath` /
  `groupLink`, or `BuildConfig.GROUP_CASTS` / `GROUP_CASTS_WIRED`:** READ ADR 2026-12.f92p and C-3.15-20 — a member casts
  only its own frames, a chunk only for a member in the session no radio reaches, never while a re-mint is owed or under
  a key a leaver holds; on a ticket-gated spool a chunk needs a ticket or a member's `c` while a HERE or LEAVE goes
  regardless (the amendment of 2026-12-05, #380); a cast is relayed nowhere, and the radio copy behind a cast still
  does a first copy's work. **Before touching the call screen's relay notice — `ScopeSync.groupCastReach`,
  `GroupCastReach`, `GroupRelayGap`, `GroupCastPolicy.relayGap`, `MeshManager.groupRelayGap`, `TalkLinks.groupRelayGap`,
  `WalkieTalk.relayGap`, `groupRelayGaps` or `RelayGapNotice`:** READ C-3.15-21 and the f92p amendment that brought it — it names a
  relay only when one is why a member out of range hears nothing, never while a re-mint or a leaver's key holds the
  casts back.
  `BuildConfig.GROUP_MESH_CALLS`, on in every build since 2.14.0-alpha.0 and off with mesh calls
  (the slim APK; `-PgroupMeshCalls=`). A call is a session
  whose id its starter mints; members announce it by `gcall` beacons (HERE with the talk key, LEAVE with the kid), and
  each chunk is one signed `gtalk` frame per link, one relay hop, never custodied; an overhear on a link leaves its sender out
  of a relay of either type and never cancels it (`MeshRouter.countOverheard`, `firstHeard`; off a link a hop is a
  claim, #283). Every phone holding the group reads the beacons, joined or not: each member is in one session of a group at a time, the one its newest-stamped beacon
  names, so a recording or a LEAVE re-aired never moves anyone (C-3.15-5); a session this phone is not in is an
  `offers` row, which the heads-up (`GroupCallAlerts`: one per group, never for a session joined or left, sound at most
  once in 10 minutes) and the call's card in the thread offer. Glare moves a joined phone to a session more members are in (ties to
  the smaller id) only once it was beaconed twice, at most once a minute and three times an hour (`GLARE_FLOOR_MS`,
  `GLARE_PER_HOUR`): each move seals two beacons, and the design passes of 2026-11-26 found a member grinding ever-
  smaller ids could otherwise burn every joined phone's group chain past its receivers' daily adoption budget. A change
  of the roster (`setMembers`) mints a new own key, at most one a minute and two a day per group (`REKEY_FLOOR_MS`,
  `REKEYS_PER_DAY`, held back to the next tick past them; a glare move while one is due spends it): each mints an
  epoch, and the security review of 2026-11-26 found a member flipping leave and rejoin could otherwise run every
  joined phone past its receivers' daily adoption budget. Past that budget a member who came back is handed each joined
  member's HERE pairwise on their DM ratchet (`GroupCallManager.onRejoin` / `pairwiseDue`, `PairwiseWindows`, `beaconRound`,
  `MeshManager.sendGroupTalkKeyTo`; C-3.15-14, the crypto rules in `crypto.md`'s group walkie entry). A block only filters what plays. Leaving emits `GroupCallLeft`:
  `GroupCallUpkeep` sends the LEAVE; the thread's card (`GroupCallLog`, C-3.15-10) is one row per call under an id this
  phone minted, never a peer-chosen one;
  `GroupWalkieEntry.leaveGroup` sends the LEAVE itself before a local group leave. No intent, route extra or
  notification action joins a call: the thread's button alone. One call at a time across the two managers; the
  members' bursts play one after another in arrival order, none more than `WalkiePolicy.GROUP_MAX_LAG_MS` behind
  (`TalkQueue.maxLagMs`), the time this phone held its own talk button left out (`HeldTime`); a group session takes no reports (C-3.11-10) or casts, and its transcript names each line's
  speaker. The call surfaces (the system's call, `CallService`, `CallBar`, `CallActionReceiver`, `CallActivity`) follow
  `CallControl`, which is `ActiveCalls` where the group walkie is wired: the session drawn as a connected, outgoing
  walkie call on its group under `callId`, ended once left; answering, declining, ringing and calling back stay the
  1:1 call's (`CallController` still follows `CallManager` alone). The frames, the beacon's seal and the router's
  verify-before-relay are the crypto plane's: READ `crypto.md`'s group walkie entry. The replay window is the call
  layer's `GroupCallManager.FRESH_MS` (60 s either way of this phone's clock, the maintainer's call of 2026-11-25), and
  `KEEP_AFTER_LEAVE_MS` / `TOMB_MS` (twice it) keep a left session's floors and retired kids, and each member's newest
  beacon, for as long as a recording could still pass it.
- **When touching `ptt/` (`PttController`, `PttLimits`, `PttSession`, `PttService`, `PttCuePlayer`, `AlarmCueSpeaker`,
  `PttNoteSender`, `PttPinGate`, `PttPins`, `PttWakeLock`), the `PttButtonChooser` seam, `ui/ptt/` (`PttSettingsScreen`, `PttSettingsViewModel`,
  `PttTargetNames`, `PttTargetScreen`), `ui/voice/MicTurn`, `res/raw/knit_ptt_*.wav`, the `PttButtonLink` seam in `ptt/PttButton.kt`), `data/settings/PttPreferenceStore`,
  `SettingsKeys.PTT_PREFIX`, `di/PttWiring` (`PTT_WIRED`, `BuildConfig.PTT_BUTTON`, `-PpttButton`), `app/src/ptt/`,
  `WalkieTalk.serving` or the debug `PttBridge` / `BridgedPttButtonLink`:** READ ADR 2026-12.9f2t (GitHub #71), then ADR
  2026-11.ry36 and 2026-10.79yb. A hardware button's down talks in a connected walkie session, else records a voice note
  to one pinned DM or group, else cues "nothing"; it never starts or joins a call, and a call holding the microphone
  takes nothing. The microphone in the background needs `PttService` started from Knit's own UI and nothing else (no
  receiver, deep link, extra or notification action arms it; never sticky). **No tone, no recording**: the alarm-stream
  start cue must play to its end (the track's playback position; a vibration is no proof it was felt). The cues are
  Knit's own sounds from `scripts/gen-notification-sound.py`: change one there, never by hand. An open-microphone budget
  (5 min per 10 min, walkie and notes together) refuses; three captures in a row run to their cap disarm. Every exit is
  a `PttControllerTest` case: up, a lost link and the caps send; disarm, the service stopping, the target going invalid,
  the chat's recorder and a revoked RECORD_AUDIO cancel; a call starting or a walkie connecting sends the note. The note
  budget refuses (it never disarms, the user's call of 2026-12-13); only a press storm or the 12 h expiry disarm. Every
  `ptt_` key is transient (no backup carries a pin). A note goes only to the conversation pinned at the press, checked
  again after it is stored and right before `sendChat`; the check asks `OfferedConversations`, never `ConversationGate`,
  and **refuses when it cannot tell**. What the user sets (the chat, the mode, Forget) is written on the app's scope, never a
  screen's; arming and disarming run whole inside `PttSession`'s lock. `MicTurn` belongs to the recording, never to whoever stops it. The notification is `VISIBILITY_PRIVATE`. The button's link
  (`mesh/bluetooth/ptt/`) is the Bluetooth plane's: READ `bluetooth.md`.
