---
id: "2026-10.kw29"
slug: a-call-whose-microphone-captures-only-zeros-falls-back-to-the-recognition-source
title: "A call whose microphone captures only zeros falls back to the recognition source"
date: 2026-10-14
topics: [calls, audio, reliability]
---

# ADR 2026-10.kw29 — A call whose microphone captures only zeros falls back to the recognition source

Status: Accepted (2026-10-14)

**What was observed.** A live call from the lab's Moto G Power (a TrebleDroid GSI, API 34, over its Android 11
vendor; ADR 2026-10.w3dw) reached the Pixel 9 as silence, while the same phone's walkie bursts were heard. The
2026-10-08 logcat says why. The call's audio module records from `VOICE_COMMUNICATION` (libwebrtc's default) in
Telecom's communication mode, which the vendor's `msm8974` audio HAL maps to its VoIP record route:
`audio_route: unable to find path 'audio-record-voip'`, then `start_input_stream: cannot open device
'/dev/snd/pcmC0D6c'` four times a second. The framework fills the stream with zeros. libwebrtc saw nothing wrong
(`verifyAudioConfig: PASS`), and with no Opus DTX `bytesSent` rose the whole call. The walkie records from
`VOICE_RECOGNITION`, the ordinary route.

**What changed.** Two halves (docs/VOICE_CALLS.md C-3.13-12, C-3.13-13):

- **A profile per phone.** `call/CaptureHealth` picks `STANDARD` (`VOICE_COMMUNICATION` with the platform's echo
  canceller and noise suppressor) or `FALLBACK`. The fallback records from `VOICE_RECOGNITION` with those effects off,
  so libwebrtc reports no built-in canceller and runs AEC3, its noise suppressor and its gain itself. A generic image
  over an older vendor (`DeviceImage`) opens every call on the fallback, and so does a phone where a call has already
  gone silent (the verdict under the app version + OS build, `data/settings/CaptureStore`, out of backups).
  `WebRtcCallMedia` builds its audio module and factory per profile and rebuilds them between calls when the profile
  changes, never under an open session.
- **A watch on every call.** `ui/call/CaptureTap` is the module's `AudioBufferCallback` (the webrtc-sdk build's hook,
  called after every 10 ms read on the record thread). It also takes the module's record error and state callbacks,
  and feeds a pure `CaptureWatch`. Three seconds of digital silence while unmuted, or a record error, is a dead
  microphone. A real one's noise floor never reads exact zeros. The platform's mute (`isMicrophoneMute`) and a client
  the system silenced (`isClientSilenced`, the C-3.13-10 case) are excused, asked only as a run completes. A dead
  standard path switches mid-call: `setAudioRecordEnabled(false)` makes the module release its own `AudioRecord` and
  hand our callback an empty buffer. The tap then fills each buffer from a recorder of its own (`VOICE_RECOGNITION`,
  then `MIC`), whose blocking read paces the record thread. There is no renegotiation, and the next calls open on the
  fallback. Dead on the fallback too, or silenced, the call screen's note says the peer cannot hear this phone and why.
  The diagnostics card reads the `media-source` and `inbound-rtp` `audioLevel`s.

Alternatives: renegotiating a fresh peer connection on a new module mid-call (heavy, and ICE restart is unbuilt). A
second recorder beside the module's (on the GSI the policy opens one input stream at the highest-priority source, so it
would record the same zeros). Leaving the hardware effects on with the fallback source (they attach to the voice-call
session; the fallback would run with no echo canceller at all). A blanket `MIC` everywhere (it loses the platform's
canceller on every phone that has a working VoIP route).

**What it costs.** A switched call runs the rest of its length with no echo canceller. libwebrtc configured AEC3 off
when the module reported a hardware one, and that is fixed for the session. On the loudspeaker the peer may hear
itself back until the call ends. The fallback's source may not follow a Bluetooth headset's microphone the way
`VOICE_COMMUNICATION` does. A walkie with a headset still records from `VOICE_COMMUNICATION` (C-3.13-7), unchanged
here. The three-second window is a judgement: a route change's gap is shorter, a caller's patience longer. Tests:
`CaptureHealthTest` (policy, store, watch), `CaptureTapTest` (a call's end), `CallStatsReaderTest.theMicrophoneAndTheHeardLevelsAreRead`.
Device trial 2026-10-14, Moto + Pixel 9: the Moto's live call on the fallback reached the Pixel at −76 to −39 dB, and
the Pixel switched about 3 s into `…debug.CALL --es op capture --es fault silence` and was heard again. The trial found
that `end()` runs before the module stops recording: a switched call's hang-up reopened the tap's recorder and spun the
record thread into a stale DEAD. The tap now keeps the call (`calling`) apart from the switch (`external`), opens
nothing and judges nothing past the end, and paces the module's thread until it stops.

## Amendment 2026-12-05 — the module is released once no session holds it

The decision kept one audio module and factory alive between calls, rebuilt only when the profile changed. A session
that closes before it ever connects leaves that module's recorder running: the native side starts recording at open,
and closing the peer connection never asks it to stop. On 2026-12-05 a Pixel 7's 1:1 call to a phone whose Knit was
force-stopped ended `NO_ROUTE` at Calling after 16 s, and its `VOICE_COMMUNICATION` record ran for 7.5 hours, silenced
while Knit was in the background and live again each time it came to the foreground, until the process died. The next
connected call reuses the running recorder and stops it at its own hang-up, so a hang-up after a connected call never
showed the fault. The webrtc-sdk build's `requestStopRecording()` cannot stop it: it stops only what the client started,
not what the native side asked for.

So `WebRtcCallMedia.releaseIdle` disposes the factory and releases the module once no session is undisposed and no
probe runs. It is asked after each session's connection is freed (`WebRtcSession.close`'s `onDisposed`, after
`pc.dispose()`) and after each probe, on `Dispatchers.Default`: a hang-up closes the session on Main, and the dispose
joins the factory's threads and the record thread. It decides on sessions not yet disposed, not on the open list,
since a closing session leaves that list before its connection goes, and `audioFor` asks the same before it swaps a
profile.
`open` holds `audioLock` until the session is counted, so a release never frees the factory a new session is opening on.
The next call builds a fresh module. The tap's `end()` still runs first (`onClosed`), before the module stops recording.

Emulator trial 2026-12-05, two `Knit_Mesh_BT` (API 36) instances: before the change, a live call to a force-stopped
contact ended `NO_ROUTE` after 16 s and `dumpsys audio` still showed Knit's record active and not silenced a minute
later, with `RECORD_AUDIO` running. After it, `stopRecording` comes 1 ms after `webrtc: closed`, and connected calls
both ways capture (`call capture: LIVE`) and leave no record behind.

Device trial 2026-12-06 on a Pixel 8 (Android 17), the change over main `bd665987b`. A live call to a retired contact
ended `NO_ROUTE` after 16 s: `stopRecording` came 2 ms after the end, the record stopped, and the module was released.
A second call hung up at Calling did the same. The Calls screen's Test, run against an unroutable STUN address, built
the module without starting the recorder and released it 8 ms after the probe's answer. `dumpsys audio` showed no
Knit record after each step. Connected calls were left to the emulator trial above.

Emulator trial 2026-12-06 on main `fa4f3f8e9`, which also undoes an open that fails part way and closes a session step
by step before the factory goes. Two `Knit_Mesh_BT` (API 36). After each of these, `dumpsys audio` showed no Knit record
and `dumpsys appops` no running `RECORD_AUDIO` on either end, read 0.1–0.5 s after the end: a call to a stopped Knit
left to end `NO_ROUTE`, one hung up at Calling, a connected call hung up from the caller, and a connected call carrying
a spool's TURN credential. A failed open was not tried: nothing in a debug build makes one fail.
