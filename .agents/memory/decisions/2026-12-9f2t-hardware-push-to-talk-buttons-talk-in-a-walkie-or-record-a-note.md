---
id: "2026-12.9f2t"
slug: hardware-push-to-talk-buttons-talk-in-a-walkie-or-record-a-note
title: "Hardware push-to-talk buttons talk in a walkie or record a note"
date: 2026-12-13
topics: [calls, ble, privacy, security]
---

# ADR 2026-12.9f2t — Hardware push-to-talk buttons talk in a walkie or record a note

Status: Accepted (2026-12-13; `ptt/PttController`, `PttSession`, `PttService`, `PttCuePlayer`, `ptt/PttButton.kt`,
`data/settings/PttPreferenceStore`, `di/PttWiring`, `mesh/bluetooth/ptt/`; behind `BuildConfig.PTT_BUTTON`, off in
release until its device trial). GitHub #71.

GitHub #71 asked for a Bluetooth push-to-talk button, for a paraglider sending voice notes off-grid. The buttons it
names (Pryme BT-PTT-Z, IASUS, Klein Blu-PTT, the PTT-Z01 clones) send no key events. Each is a BLE peripheral that
notifies press and release on a GATT characteristic, and the app is the central. Our stand-in, a BTECH BS-PTT
("PTT-1"), was captured on 2026-12-13: a public TI address, service `FFE0` in its advert, `FFE1` read + notify, exactly
`01 00` for down and `00 00` for up, the current state notified at subscribe, and GATT served unbonded. It has no HID
service, so Android bonds it but never makes it an input device.

## What a press does

A down resolves one target. A connected walkie or group-walkie session talks (`WalkieTalk.press`). Otherwise a valid
pinned conversation gets a voice note, recorded while the button is held and sent at the release. Otherwise the cue
says there is nothing to talk to. A live Knit call or a phone call holding the microphone takes nothing. **A press never
starts or joins a call** (ADR 2026-11.ry36). Only a DM with an accepted, unblocked contact or a group this phone is in
can be pinned, never a room, and the pin is checked at the press and again at the send.

*Rejected:* media and HID keys. Media keys go to whichever app holds the media session. Volume keys reach only the app
on screen, or an accessibility service. Many remotes send down and up in one blip, so a hold is impossible. And during a
call, Telecom owns the headset button.

## The microphone in the background

Android gives a background app a recorder that reads zeros unless a microphone foreground service was started while
the app was on screen. Arming starts `PttService` (`microphone|connectedDevice`) from Knit's own UI and nowhere else.
No boot receiver, deep link, intent extra or notification action arms or retargets it, and it is never sticky.

The P9 probe (2026-12-13) recorded real audio on a button press with Knit sent Home, with the screen off, with Knit
swiped from recents, and in forced deep Doze. Its peak was 2.7k–6k and its rms 326–559, with only the first buffer
zero. appops showed the access move from `top-s` to `fgsvc-s` mid-take and stay allowed.

## Bounds on a capture nobody may have meant

**This is a bounded exception to the security reviewer's shape 18.** A capture runs in the background only while the
button is armed, and only from a press to its exit, always behind a start cue. An unbonded button with a fixed address
can be cloned by any radio in range while the real one sleeps, and its unencrypted notifies tell a passive listener when
the user talks. So:

- **No tone, no recording.** Every start plays a vibration (alarm class on API 33+) and a tone on the alarm stream.
  Media volume does not mute that stream, and DND's priority mode lets it through: on the P9, the beep was heard and
  the buzz felt in forced deep Doze and under DND priority. The microphone opens only if the tone played
  (`PttCuePlayer`). A vibration that did not throw is no proof it was felt, because haptics can be off in Settings
  with the vibrator still present. So alarm volume at zero, or DND's total silence, leaves the button unable to
  record.
- **Exits.**
  - Up sends.
  - A lost link sends what was said, with its own cue (a clone controls "up" anyway).
  - The cap sends: 120 s held, 60 s in toggle mode; a held walkie burst keeps the walkie's own 30 s cap.
  - A call starting, or a walkie session connecting, sends the note.
  - Disarm, the service stopping, the target going invalid, the chat's recorder and RECORD_AUDIO revoked each cancel.
  - A burst whose walkie session ended under it is dropped at the next tick, so a button that never sends up cannot
    hold the arming expiry off.
  - A phone call (in call, ringing, screening) always holds the microphone. A walkie session explains only
    `MODE_IN_COMMUNICATION`.
  - Every exit is a `PttControllerTest` case, and so is the clone's own sequence: down, wait the cap less a second,
    up, again.
- **Limits** (`PttLimits`).
  - At most 30 notes start per 10 minutes, at least 2 s apart. Past either, the note is refused with a cue and the
    button stays armed.
  - **Open-microphone budget.** At most 5 minutes of open microphone per 10 minutes, walkie bursts and notes together.
    Past it, a press is refused with a cue. The per-press caps alone let a cloned button hold for 29 s, release and
    press again, keeping the microphone open nearly all the time (security review, 2026-12-13).
  - **Capped run.** Three captures in a row that each end within 2 s of their cap (the walkie's own 30 s, or the
    note's or toggle's) disarm. A hand rarely does that; a stuck or cloned button always does.
  - More than 30 presses in a minute disarms.
  - Armed for 12 h with no press, the arming lapses.
  - *Departure from the design review:* the reviewer asked for a disarm on the note budget. The user judged 10 notes
    per 10 minutes far too few for a flight, and a disarm in the air needs the phone out and Knit on screen to re-arm.
    A refusal bounds the rate and the custody cost just as well.
- **Visibility.** The notification is `VISIBILITY_PRIVATE`, and its public version names no one. Every note lands in
  the user's sent history.
- **Ordering.** The link decodes on the binder thread and only queues. One consumer feeds the controller in order,
  under one lock, because a press suspends while the walkie's microphone opens. The stand-in batches quick taps into
  one connection event, in order.
- **No backup carries the record.** Every `ptt_` key is in `SettingsKeys.TRANSIENT_PREFIXES`
  (`PttPreferenceStoreTest`), so a restore never brings back a pin to someone since blocked or a group since left.

## The link

`mesh/bluetooth/ptt/` is the Bluetooth plane's, over `BoardGatt` (ADR 2026-11.gsqu).

- **Decoding.** Each family has a table of exact bytes, and anything unlisted is `Other`, never a press.
- **Dialing.** One direct dial on arm. After that, `autoConnect`, re-registered on every adapter on edge. A sleeping
  puck does not advertise, so a direct dial to it times out: status 147 on the P9.
- **Arbiter.** The `ptt-dial` tag is held for connect and setup only.
- **Needs pairing.** An authentication status at subscribe is terminal, with no background retry.
- **Reconnecting.** The subscribe's state notify recovers the press that woke the puck. On the P9 that first notify
  read `01 00` while the button was still held.

## What it costs

- **Connection slots.** The button takes one of the host's 8 LE connections, beside the mesh's links and a LoRa board.
- **Cue delay.** The cue adds about 400 ms between press and microphone. Without it, the press reached the microphone
  in 18–95 ms.
- **Re-arming after a restart.** A process death or a reboot disarms, and re-arming needs Knit on screen.
- **No tone means no button.** DND's total silence, or alarm volume at zero, mutes the start tone, so the button
  records nothing.
- **iOS.** iOS is not covered here; it has its own background-audio rules.

## Amendment (2026-12-15): the cues are Knit's own sounds

The first device trial (P9 with the BS-PTT, to the P8) passed for walkie bursts, but the maintainer heard the platform's
tones as another app's: the start cue sounded like Android's call-end tone, and the error cue was harsh. The cues now
play ten sounds of their own, `res/raw/knit_ptt_*.wav`, in the felt of Knit's message sound (ADR 2026-10.xukf). The
maintainer picked the start ("Go", a short-long step up to A5) and the error ("Not now", two low muted taps) from four
takes of each, and accepted one proposal for each of the other eight.

- **The proof is stronger.** `ToneGenerator.startTone` said only that a tone was asked for. `AlarmCueSpeaker` holds the
  whole sound in a static `AudioTrack` on the alarm usage, and the start cue is true only when the track's playback
  position reached the sound's end. A track that was made and never ran opens no microphone.
- **A new cue cuts off the last.** The press that wakes a sleeping button lands about 100 ms into the "connected" cue,
  which now rings for 0.55 s and would otherwise be recorded at the start of the burst.
- **WAV, not Ogg.** 24 kHz mono, 16-bit, 250 KB in all. No decoder sits between a press and its tone, and none can fail
  there. A build without the button drops the files with the code that names them.
- **The start cue stays within 0.2 s**, because the microphone waits for it (`PttCuePlayerTest`).
