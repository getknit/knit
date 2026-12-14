---
name: debug-bridge
description: Drive and verify Knit on a device or emulator through the headless debug bridge (`am broadcast` to `app.getknit.knit.debug.<ACTION>`, replies as JSON) — send a message on one phone and confirm it landed on another without screenshots, read mesh state, check custody / spool / ratchet convergence, run a LoRa, direct-transfer or Wi-Fi Aware fault trial on a locked lab device, or post a fixture notification for a UI test. Use whenever a task says run it on a device, check it on the phones, lab trial, device trial, soak, convergence check, `KnitBridge`, or names any `…debug.<ACTION>`; and before adding a bridge action.
---

# Debug bridge

Debug builds carry an exported receiver (`app/src/debug/.../debug/DebugBridgeReceiver.kt`) that calls the
mesh directly and answers in JSON, so an agent can drive the send→verify loop with no UI and no screenshots.
This skill is the procedure. The per-action extras and reply fields are in
`.agents/context/debug-bridge.md`, and this file points into it rather than copying it.

## Gate 0: whether you may

Obey `.agents/rules/devices.md`. An emulator is fair game. A physical phone, including every lab phone on
network adb, needs the user's go-ahead **for this task, every time**. Being reachable in `adb devices` is not
permission, and neither is a yes from an earlier task. Never toggle Wi-Fi over adb on a lab phone. Always pin
the target with `-s <serial>` or `ANDROID_SERIAL`: several devices are usually attached.

## Gate 1: a debug build that matches

- The bridge exists only in debug builds. A release or `nonMinifiedRelease` install answers nothing.
- Install with `./gradlew :app:installDebug`. Don't `adb install` the `intermediates/apk` file, which AGP 9
  never rewrites.
- A lab phone may run a feature branch with a newer Room schema than yours, and installing over it half-runs
  the app. Check what the device has before you install, and say what you replaced.
- After an install the package is in the stopped state. `scripts/bridge.sh` delivers to it anyway
  (`-f 0x20`). A hand-written `am broadcast` without that flag gets an empty reply until the app is opened.

## The call

```sh
scripts/bridge.sh <serial|-> <ACTION> [am-extras…]      # JSON on stdout; "-" = $ANDROID_SERIAL
scripts/bridge.sh emulator-5554 STATE | jq '{self, health, reachable}'
scripts/bridge.sh - SEND --es text 'hi there 😀' --es conv nearby
```

The script single-quotes every extra for the device shell, adds `-f 0x20` and `-p app.getknit.knit`, pulls
the `data="…"` out of `Broadcast completed`, and falls back to the receiver's `KnitBridge:I` log mirror
(only lines newer than the call). It exits 1 with a hint on stderr when nothing parsable came back. A
refusal is still a reply, though: a missing extra answers `{"status":"error","message":"missing 'path'
extra"}` with exit 0, so check `.status` (`jq -e '.status == "ok"'`) before reading fields. Extras use `am`'s
own flags: `--es` string, `--ei` int, `--ez` bool.

If you must write the raw form, quote the whole remote command and single-quote the values. adb re-parses
on the device, so a bare `--es text "hi there"` arrives as `hi`:

```sh
adb -s A shell "am broadcast -f 0x20 -a app.getknit.knit.debug.SEND -p app.getknit.knit --es text 'hi there' --es conv nearby"
```

## The core loop

1. `STATE` on each device: note `self.nodeId` and confirm the other side is in `reachable[]`. A peer that
   isn't there is a radio problem, not a delivery one. Read `transports[]` (per-radio `health`, `linked`,
   `nearby`) first, then `meshEnabled`, `meshPaused` and `meshStartDeferred`, any of which leaves a mesh
   that looks alive with no peers.
2. Act on A, e.g. `SEND --es text '<unique body>' --es conv <nearby | peerNodeId | g-…>`. Use a body you
   can grep for (prefix it `soak ` or `burst ` so `PURGE` can clean it up later).
3. Verify on B with `STATE --es conv <id>`: the body appears in `messages[]`. Then, if the test is about
   the ✓✓, read A's own row (`mine: true`) until its `received` flips: that flag is the delivery tick
   coming home to the sender, not something the receiver's row carries. Poll in a bounded loop. Never
   trust one bare `sleep`: delivery order and timing across radios are not promised.

```sh
for i in $(seq 1 30); do
  scripts/bridge.sh B STATE --es conv nearby | jq -e --arg b "$BODY" '.messages[] | select(.body == $b)' && break
  sleep 2
done
```

## Which oracle answers which question

| Question | Action | Read |
|---|---|---|
| Did it arrive? | `STATE --es conv <id>` on the receiver | the body in `messages[]` |
| Did the ✓✓ get home? | `STATE --es conv <id>` on the sender | its own row's (`mine: true`) `received` |
| Did a reaction or typing cue land? | `STATE` on the receiver | `messages[].reactions`; `typing` |
| Do two nodes carry the same custody? | `STORE` on each | `liveFingerprint` equal across devices (never `allFingerprint`); `digestVersion == liveFingerprint` on each |
| Which frame is stranded? | `STORE` | `allIds` sorted per device, then `comm` between devices |
| Is the Internet plane converged? | `SPOOL` | per scope `local == spool`, `invalid` 0, `lastError` empty, `connected` |
| Will a relay take this phone's photos? | `SPOOL` | per spool `uploads` (`open`, `locked:<why>`, `spent`) beside `entGates`; `uploadLimitChunks` for the ticket's `am` |
| Is a free ticket coming? (experimental) | `SPOOL` | per spool `freeKey` (`none`/`asking`/`held`/`declined`/`backoff:<ms>`) and `freeIssuer` |
| Is a DM session healthy? | `RATCHET` | `hasSession` and `confirmed`; `peerPrekeyPinned` before any reset |
| LoRa range or airtime? | `LORA` | `loraSent`/`loraReceived`, `loraNakByReason` |
| Why didn't a transfer start? | `XFER` | `refusal` **first**, then the live transfers |
| Why didn't a call connect? (experimental) | `CALL` | `call.phase` + `reason`, then `route`; `op=turn` for TURN; `direct` for the Wi-Fi Direct leg |
| Where is a call's audio going? (experimental) | `CALL` | `call.audio.current` among `available`; `op=audio --es to <kind>` moves it |
| Did a walkie burst transcribe? (experimental) | `STT` | `stt.state` `ready`, then the burst's `transcript` line `state` + `text` |
| Is the mesh paused? | `STATE` | `meshPaused` / `meshPausedUntil` |
| Why is there no update hint? | `UPDATE` on the older phone | `heard[]`: `hint`, then `why` |
| What did the spool or a link do? | `FIELDLOG --es op tail --es kinds …` | the lines (switch it `on` first) |
| Is this peer a contact, blocked, a request? | `CONTACT --es peer <id>` | `standing` |

Each row's caveats (the `retiring` and `accounted` spool fields, the TTL edge on `allFingerprint`) are in
the context doc. Read its bullet before you call a result converged or diverged.

## Action index

Extras and reply fields: the action's bullet in `.agents/context/debug-bridge.md` under *Headless bridge*.

- **Messaging:** `SEND`, `EDIT` (edit our own message, ADR 2026-12.awwd), `SENDIMG` (stage the file into app storage with `run-as` first; `--ez file true` for a
  non-image), `SAVEATT` (Save into app storage, to pick it again), `STICKER` (the sticker tray: list, save, remove,
  send; sticker packs other apps added: packs, import, unpack, packsend), `REACT`,
  `TYPING`, `READ` (mark read as the chat screen does; the author's `STATE` `readBy` is the oracle), `MKGROUP`, `LEAVE`, `DELETE` (the long-press Delete: rows gone from the chat, custody kept), `PURGE` (clean
  soak traffic off every phone, custody too), `RESETDB` (empty the database, keep
  the identity, profile and settings; pause first).
- **Mesh state:** `STATE`, `STORE`, `HEAL`, `PAUSE`, `RESUME`, `BLECAP`, `NANOFF` (Wi-Fi Aware off, Bluetooth
  alone), `AWARE` (the person's Settings › Wi-Fi Aware switch), `LOWPOWER` (low-power mode's switch and posture; not
  offered since #44), `PTT` (the hardware push-to-talk button: state, presses without a button), `PHY` (the Coded PHY experiment), `LINKTUNE` (ask a Bluetooth link for a PHY, priority or MTU; the 1M/2M
  file budget and the link boost's A/B switch on any debug build — the #120 drain trial), `ADVERT` (the blinded
  advert's switch, form, rotation count and each peer's dial role), `ADVERT_ROTATE` (one forced rotation), `SCAN`
  (hold the Bluetooth scan at the hunt's gap for a trial, bounded; costs battery while held), `KEYS`
  (the presence keys: own generations and audiences, what each contact handed us, the counts).
- **Planes:** `SPOOL`, `COMMONS`, `LORA`, `LORATX`, `LORAPROV`, `XFER`, `CALL` (experimental voice calls), `LINK`
  (direct Internet links with a contact, the a5yj spike), `WEAR` (Settings › Watch and whether the watch status
  server is up), `STT`
  (the walkie transcript's model and lines), `TRANSLATE` (the offline translation spike's models and bench;
  `-Ptranslate=true` builds only), `USBCTL` (the USB control spike's switch: knit-cli over Android Open Accessory),
  `UPDATE` (peer updates: the state, and the chat's Ask, Send, Not now and Install).
- **Identity, crypto, data:** `INTRO` (contact cards), `CONTACT` (a peer's contact standing; Accept, Decline, Block,
  Unblock, Remove, Verify), `FACE` (the user's own photo for a peer: state, set, clear, and the ask that probes it never
  leaves the phone), `RATCHET`, `BACKUP`.
- **Diagnostics:** `FIELDLOG` (the field log's switch, a filtered tail, and an export to pull for `scripts/fieldlog.py`).
- **Fault injection and trials:** `NANFAIL`, `NANSTORM`, `NANREFUSE`, `NANICM`, `NANDIAL`, `NANINIT`,
  `NANMSG`, `NANDORM` (Wi-Fi Aware dormancy: hold awake, force dormant, the duty interval), `MODEL`. Each has a negative control in its bullet; run it too.
- **UI-test fixtures:** `FLAGMSG`, `FLAGBLOB` (a flagged verdict on a message's attachment or poster), `MSGNOTIF`, `REQNOTIF`, `REVIEW`.
- **Demo builds only** (`-PseedDemo` / `-PdemoDirector`): `DEMOCALL` (the scripted peer of the demo's calls),
  `DEMOGO` (cue a director scene that holds for it).
- **Media and packaging probes:** `WEBPPROBE`, `WEBPCONV`, `WEBPCHECK`, `SHAREAPK`.

## When it answers nothing

- `result=0` with no `data=`, and nothing under `KnitBridge` usually means the action isn't in the debug
  manifest's `<intent-filter>`, or is misspelt. It can also mean a non-debug build. Without `-f 0x20` it can
  be a stopped package. A sender other than the shell (another app's `sendBroadcast`) is never delivered: the
  receiver requires `DUMP`.
- A text cut off at its first space means it went through a raw `adb shell` without the inner quotes.
- `missing 'path' extra`, or a path the app can't read: scoped storage means the app can't read `/sdcard`
  or `/data/local/tmp`. Copy the file in with
  `adb shell "cat /data/local/tmp/x | run-as app.getknit.knit sh -c 'cat > files/x'"` and pass
  `/data/data/app.getknit.knit/files/x`.
- `error` from `COMMONS` means the build hides the commons (`BuildConfig.COMMONS`).
- A reply that looks healthy while nothing moves: read the oracle's caveat fields (`lastError`,
  `refusal`, `declined`). Most gates in the mesh return silently, and these fields exist to tell them apart.

## When the UI is unavoidable

Use the stable resource-ids, cold-start navigation (`--es demo_route chat/<id>`), and the rule that popups,
dialogs and bottom sheets don't surface their test tags. These are the *Stable resource-ids* and *Cold-start
navigation* sections of the context doc. Prefer a bridge action over driving a sheet. `XFER` exists partly
so nobody has to drive the consent sheet.

## Adding an action

1. A branch in the `when` in `DebugBridgeReceiver` and an `ACTION_` constant.
2. An `<action>` in the receiver's `<intent-filter>` in `app/src/debug/AndroidManifest.xml`. Without it the
   broadcast is never delivered, and nothing errors.
3. A bullet in `.agents/context/debug-bridge.md` covering the extras, the reply fields, what the oracle is,
   and the negative control if it injects a fault.
4. A word in this skill's action index.

Check for drift after any change. This must print nothing:

```sh
comm -3 <(grep -oE '"app\.getknit\.knit\.debug\.[A-Z_]+"' app/src/debug/java/app/getknit/knit/debug/DebugBridgeReceiver.kt | tr -d '"' | sed 's/.*\.//' | sort -u) \
        <(grep -oE 'debug\.[A-Z_]+' .agents/context/debug-bridge.md | sed 's/.*\.//' | sort -u)
```
