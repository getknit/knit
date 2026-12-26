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
  With none left, the mesh gives one link up until the disarm (the second 2026-12-15 amendment).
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

## Amendment (2026-12-15): a full connection table, and the link the mesh gives up

**The fault.** On the P9 (Android 17) the armed button went dead. Android's GATT table holds 8 LE connections for the whole
phone, and all 8 were taken: five mesh links, a MeshCore board, and two other apps' devices. The stack accepted the
button's connection, found no entry for it and let it go (`Disconnecting address … due to out of resources`). Knit got no
callback, and its background registration was dead afterwards. A press did nothing until the 30-minute re-registration, even
once a slot was free.

**Noticing it.** Only the ACL broadcasts show the drop, and not reliably: for three of five refusals the disconnect came
alone. So any edge for the armed address with no connect within 2 s is a drop. A direct dial is told (status 133, about
27 ms before the edge), so a refusal waits 1 s for that edge. A link's own disconnect can come 535 ms into the next
registration, and one came 5.14 s after Knit closed the client itself, so one is swallowed for 10 s after a client that had an
ACL ends. Those seconds count awake time only: Android holds a broadcast to a background app for a moment of awake time, so
on a phone that suspends as the button goes to sleep it arrives at the next wake. Mistaking one for a drop would cost the
mesh a link. A client that never had one owes none, and
the next disconnect is a drop: the direct dial after arming runs out in silence, and a press in the next second must not be
missed. Any refusal with an edge counts as a drop, whatever its status: a connection that never establishes raises no ACL
broadcast (by AOSP source and one P9 sample), so a puck at the edge of range is not taken for a full table. A drop is
not a refusal: the address is fine, and no refusal streak moves. The button registers again after 1 s, doubling to 30 s. A
30 s wake lock, once per run of drops, carries a screen-off phone through it.

**A refused puck most likely goes back to sleep.** The design assumed it advertises for 18 s after a press, so that the
same press could still connect. Observed on one button, the BS-PTT (2026-12-15): it takes a long press to wake, and asleep
it ignores short presses and does not advertise. In the full-table trial on the P9 it was refused at 17:01:00, and nothing
came for 36 s on the registration made 3 s later. So the press that meets a full table is lost, and only another long
press brings the button back. The aim is that this next one connects.

**Making room.** The maintainer accepted that the mesh gives up one link while the button is armed.

- **The first drop asks for a slot at once.** The first version waited for a second drop within a minute. With a puck
  that sleeps after a refusal that cost a second long press, and someone pressing every two minutes started a new run each time, so the mesh never gave
  anything up and the button stayed dead.
- **Knit's own short connections end first.** That version waited in case a dial or a GATT read of Knit's own had filled the
  table. Now one that is running is let end. If it had connected, it held an entry, and its ACL going down frees that
  entry: that is the slot, and no link goes. If the ACL is still up after 8 s, or the connection never came up, or became a
  link, the same ask goes on. Nothing shows an app that the table has room, so this is as close as it gets: a drop's ACL
  edges look alike whether or not the connection ever had an entry, and only Knit's own connections say which it was.
- Then an orphaned ACL is released if there is one. Only then is one link closed. No new mesh dial or GATT read starts for
  30 s, or while the ask stands. An ask no link could answer lapses after 75 s, and the next drop asks again.
- **Who goes.** This phone cannot know who else in the mesh reaches a peer. It does know whether its own Wi-Fi Aware plane
  sees that peer, so such a peer goes first, then the weakest link. An iPhone's link goes only when no other may. A peer in a
  call or a walkie session, a peer of the button's conversation, a link moving a file, a link under 20 s old and the last
  link never go.
- **At most one link per arming.** An app cannot reserve an entry, so another app may take the freed one. The button then
  keeps trying, and the mesh gives up no more.
- **The budget stays one link smaller until the disarm**, a re-arm or a terminal end. Promotion, the dials in flight and
  admission read one cap. At that budget the mesh dials nobody, not even a much stronger peer in a weak link's place: the
  swap would take the button's entry until the old link's ACL is down, it could evict a peer in a call, and the peer given
  up, near and strong, would start a chain of them. A link that ends reopens its place to anyone.
- The button is told when the awaited ACL goes down, or 8 s after a link was closed. Closing the link does not free the entry; the
  ACL does, 1.2 to 4.2 s later (ADR 2026-10.b8yf).

*Rejected:* giving a link up at arming, which costs the mesh a link on every phone with room to spare. *Rejected:* returning
the slot once the button has linked: a puck drops its link whenever it sleeps, and would meet a full table at the next
press. *Left for later:* the LoRa boards meet the same fault, and their dials do not watch for it yet.

## Amendment (2026-12-22): the puck's own connection parameters

**The fault.** On the P9 (Android 17) an armed BS-PTT lost its idle link with `0x08` (supervision timeout) about 3 min after
linking, nobody touching it, at -59 to -69 dBm. The controller's quality reports said "approaching LSTO" for that link four
times first, but a link that held got one too, so the oracle is the loss itself. Afterwards the puck slept, and only a long
press woke it. The link had settled on 90 ms, latency 19, 6 s: the puck's own request, which landed 5.6–10.4 s after the
link came up. The host keeps one set of wanted parameters per link and sends a second update only once the first completes,
so whichever ask came last is applied. Our second LOW_POWER ask, 4 s after the link came up, races the puck's, which lands
last when it arrives while ours is in flight. In five links on 2026-12-15 and 2026-12-22 the puck's came last three times.
Two of those links dropped about 3 min later, and the third's log ended first. Ours came last twice, and both links held for
14 and 25 min.

**The decision.** The link's settled parameters go to the session. A successful `onConnectionUpdated` only, since a failed
update's numbers are not the link's (2026-09.dqvb). When they give the puck fewer than 4 listens in one supervision timeout,
the session asks for LOW_POWER again. A listen comes every interval × (latency + 1). The puck's request gives 3.1–3.3,
LOW_POWER gives 5.0–5.2 on the P9, and an older stack's latency 2 gives more. The test is that margin, never one latency
or interval, so it holds for another puck or another Android version. An ask waits until sparse parameters have stood 8 s
on the elapsed clock. A newer update restarts the wait, and a fit one ends it, because an ask queued behind the puck's lands
on its own 5–5.6 s later. An ask the stack refuses, or one that brings no update, is followed by another after the same
wait. One link makes at most 3 asks, whatever became of them, then logs `still sparse … kept` and keeps those parameters.
A stack that never reports an update leaves only the timed ask, as before.

- **What it costs.** A puck that keeps LOW_POWER listens about once a second instead of about every 1.8 s, so its idle radio
  costs about twice what its own request would. The links that held already paid this. Each ask is one link-layer
  procedure, and a link makes at most 3.
- **A press is not slower.** Latency lets the peripheral skip events with nothing to send, not hold back a notify.

*Rejected:* moving the timed ask later, to land after the puck's. That would rest on one puck's timing. *Rejected:* fighting
until ours sticks. A puck that asks again after every update would keep both radios busy for the link's life. *Unproven:*
that the 8 s settle ends on time on a phone with nothing else to wake its CPU (`ElapsedWait` never wakes one). A late ask is
no worse than none. *Unproven:* that the 3 min drops come from the margin and not from the puck's firmware. Two drops in
three sparse links, and none in two at LOW_POWER, is a small sample. The device trial decides.

## Amendment (2026-12-25): a full table costs two presses, and the button says so

**The trial.** On the P9 (Android 17) with all 8 entries taken, the first press met the full table and was lost for good:
the puck slept after the refusal, as the 2026-12-15 amendment expected. The mesh gave up the Pixel 5's link. The Pixel 5
then dialed back with a growing backoff (22:53:12, :40, 22:54:05, :44), and each dial was refused at the reserved budget
(`atCap=true`). Each refused ACL held the freed entry about 7 s, so a second press in one of those windows was lost as well.
The notification went back to "waiting for the button" once the slot was freed, and never said the press was lost. A second
lost press would have left it at NO_SLOT for good: once the budget is held the reserve frees nothing more to clear it.

**Shorter hold.** Android 17 sets a 4 s idle timer of its own when a refused channel closes. The unlinked arm waited its
2 s settle, then attached (which cancels the timer) and left (which sets it afresh), so it added about 2.3 s to every hold. At
the reserved budget, a channel whose ACL connect edge is already in hand is armed after 0.3 s (`OrphanAclPolicy.settleMs`):
long enough for a disconnect edge to land, so a peer that hung up at the refusal is not dialed back. The
full settle exists only to wait for that edge, and for a link that might take the ACL over. At the reserved budget nothing is
dialed and every peer's channel is refused, so no such link can come. An edge that comes after the refusal, or a mesh with
room, keeps the settle, and every bound of #150 still applies. The line is `bt slot full: unlinked acl … arms in 300ms`.

**What the button says.** After a drop that was said, a freed slot reads SLOT_FREED: "Bluetooth was full. Hold the button
again to connect." It holds over registrations and direct dials until a link, the adapter going off or bouncing, a disarm
or a terminal end. A drop once the link given up has freed its entry reads SLOT_FREED too, since nothing more will be freed.
The budget is taken at the shed, seconds before the closed link's ACL frees the entry, so that gap still reads NO_SLOT
("trying to make room"); it ends with the freed signal, or 8 s after the shed on the clock alone. An ask that lapses with
nothing freed stops saying NO_SLOT and reads a plain wait, since nobody is making room and the next press asks again
(`PttLinkPolicy.stateFor`, `BleSlotReserve.room`).

With this puck a full table costs two presses: the first meets the table, and the second, told to, links unless a refused
peer's ACL holds the entry at that moment.

Weighed in a bluetooth-reviewer design pass and rejected:

- giving up a link this phone dialed rather than one that dials it, so the shed peer does not dial back into the table;
- non-connectable adverts while the budget is held, which would hide this phone from every peer for the whole arming;
- a second shed, which breaks the one link per arming of the 2026-12-15 amendment.

## Amendment (2026-12-26): the voice note

A press with no walkie session now records. `PttNoteSender` stands behind the `PttNotes` seam, over its own `VoiceRecorder`
and `MeshController.sendChat`. To the other phone it is an ordinary voice note, and nothing on the wire changes.

- **The gate refuses when it cannot tell.** `PttPinGate` asks `OfferedConversations` itself. `ConversationGate`, which
  notification replies use, lets a thread open when the check fails. That suits words someone just typed, not a recording
  nobody is watching. A check that throws or takes 3 s refuses and keeps the pin.
- **The pin's kind must match its id.** The chat list also offers Nearby, the bridged rooms and a commons, so "offered" alone
  would let a room's id through as a DM. A group must also have a row this phone is in. The send names a peer or a group,
  never neither, which `sendChat` reads as the Nearby room.
- **Asked at the press, and again last.** The send goes stop, store, check, `sendChat`, so a block that lands while the note
  is stored still stops it. The note is for the conversation pinned at the press. If the pin has moved or been cleared, the
  note goes to neither.
- **A pin that is gone is forgotten**, whichever check finds it: while armed, at the press or at the send. Otherwise lifting a
  block would bring it back unasked. This replaces a hook on each path that removes a conversation. *Not covered:* a pin
  that goes and returns between two armings, and a deleted chat or a dropped verification mid-note, which
  `OfferedConversations.changes` does not watch. The send catches those last two, after the note was recorded.
- **One microphone, held by the recording** (`MicTurn`). A chat's recorder ends the button's, drops what it heard and opens
  once it has closed. The button never starts while a chat records. The turn belongs to the recording's own work, so a send
  that throws cannot leave it taken. A media process that hangs over closing costs the chat 2 s once, not its microphone. A
  chat's press let go inside that wait says it couldn't record.
- **A throw is a failed note.** One that escaped would end the session, which would still read armed (security review,
  2026-12-26). Every way out closes the microphone and lets go of the wake lock.
- **A wake lock** runs from the microphone opening to the end of the send, 135 s at most: the cap is a timer, which a
  suspended CPU stretches. Refused presses take none.
- **Revoking RECORD_AUDIO** needs no exit of its own: Android ends the process.

*Rejected:* a take-back window, a few seconds in which a second press unsends the note (the maintainer's call, 2026-12-26). It
delays every note by its length and needs a cue of its own. A press under 0.7 s sends nothing. An accidental hold longer than
that does go out, after its start sound.

*Rejected:* taking the send out of `ChatViewModel` to share it. The button sends to a DM or a group and nothing else, which
is two calls; the chat routes every kind of message to every kind of conversation.

## Amendment (2026-12-26): the settings screen

Settings › Push-to-talk button (`ui/ptt/PttSettingsScreen`) arms the button, chooses the chat and the mode, and explains.
The button itself is chosen as the next amendment says.

- **The switch follows the session, never the tap.** `PttService.arm` does not start when the microphone or Bluetooth is
  not granted, and says when it is Bluetooth, which trying again does not cure. A service started without them could not claim its foreground state, which is
  a crash. An arming that has not taken in 5 s says so. The wait is the screen's, the service is not.
- **What the user decides outlives the screen.** Forget, the chat and the mode are written on the app's scope: Back straight
  after a tap would cancel a write on the screen's own, after the user was told it was done (ui-reviewer's design pass).
- **An arming lasts no longer than its button.** Arming and disarming run whole inside the session's lock, but Forget's write
  lands outside it, and an arming between the two read the old button (security review). So the armed session watches the
  stored button and ends itself when it is forgotten or replaced. A chat or a mode is stored only beside a button, so a tap
  just before Forget cannot leave one for the next.
- **A service ends only the arming it held.** Off and on again quickly, the first service's `onDestroy` could disarm the
  second arming (`PttSession.armings`), and a start that met the ending service was dropped (`stopSelfResult`).
- **No route from outside.** Any app can send the notification route, so `RouteInbox.fromOutside` takes only the two shapes
  Knit sends itself, neither of them the button's screens (the 2026-12-26 amendment of ADR 2026-10.jbsa).
- **One rule says which chat.** `PttPins` offers the chat menu's item only where `PttPinGate` would let a note go, and the
  screen says a chat is gone by that same answer. The menu and the picker set the chat and never arm.
- **The mode is followed while armed.** A capture keeps the mode it opened in; the next press takes the new one.
- **NEEDS_PAIRING and FAILED have their own words**, on the screen and in the notification, which said "waiting" for both.
- **A press is silent, and so records nothing, under a Do Not Disturb that silences alarms** or with alarm volume at zero.
  The screen says so, since nothing else could.
- **Settings' own row never reads the button's state.** `PttSession` builds the button's link, whose adapter receiver lives as
  long as the process.

## Amendment (2026-12-26): choosing the button in Android's own list

The settings screen opens Android's list of nearby devices (`CompanionDeviceManager.associate`) through the
`PttButtonChooser` seam; `PttCompanionChooser` is the Bluetooth plane's half. The system scans, draws the list and hands back
the one device the user tapped, so Knit asks for no permission and reads no other device.

- **Two services and a name.** The filters are Inrico's and AINA's services, or a name with "ptt" in any case. `FFE0` alone is
  no filter: it is the HM-10 module's generic serial service, and in our captures a battery advertised it too. Android shows a
  device that any one filter matches (read in the Android 10, 11 and 14 sources).
- **The profile may be `auto`.** It comes from the services the button advertised, when Android passes them on. Otherwise
  `PttProfiles.AUTO` lets discovery decide. Guessing `hm10` would prefer the wrong service on a button that serves two.
- **The stored button is the truth, never Android's record.** Knit asks for nothing a record unlocks: there is no companion
  service, no presence watch and no background permission. Forget and a replacement give the old record back once the store
  is written.
- **A record has one side effect.** By Android's documentation, an app that holds one may start activities from the
  background. Two of the peer update's starts are normally blocked there: reopening Knit after an install (`UpdateLanded`)
  and showing the installer's confirmation (`UpdateStatusReceiver`). With a button chosen they may go through. Accepted: the
  user asked for that install. Not tried on a phone.
- **Signing out gives the record back too**, before the wipe. Android 11 keeps it, with the button's address, when the app's
  data is cleared (read on an emulator).
- **Choosing disarms first**, and never re-arms: the screen says why the button is off. A connected button does not advertise,
  and a waiting link takes one the moment it wakes, so an armed button would be missing from the list.
- **The request comes from the screen's activity.** Android 10 to 12 cast the manager's context to an `Activity` and throw on
  any other (every choice failed on Android 11 until the emulator trial). They also drop the request when that activity is
  destroyed, so a rotation during the search ends it and the screen is back at the start.
- **Location must be on**, on every version, or the system's scan hears nothing. The screen says so and opens the switch.
- **Knit keeps its own time limit.** Android 10 and 11 stop looking after 20 s and say nothing. Newer versions report it.
- **A phone without `companion_device_setup` can't choose a button**, and the screen says so. The feature is declared
  `required="false"`, so no store hides Knit from such a phone.

- **Android's scan runs beside the mesh.** It is the system's, so `BleConnectArbiter` can't see it, and for its 20 s or so a
  mesh dial may time out and back off. Accepted: it happens only when the user asks for the list.

Driven end to end with a stand-in button (Bumble) on Android 10, 11 and 16 emulators on 2026-12-26: choosing, arming, the
link, closing the list, a rotation, Home, and Forget. Signing out was driven on 11. Android 12 to 15 and a real button are
still owed. On Android 11 the system's own list app can crash after a pick, when an earlier list was closed: it never lets go
of the closed one. The pick had already reached Knit.

*Not covered:* a button on a changing private address, chosen on Android 14 or older, where its address type can't be read.
Unless it is bonded, it is waited for and never found.

*Rejected:* a scan and a list of Knit's own. It needs the scan permission's answer and the location rules on Android 10 and 11,
to draw what the system already draws.
