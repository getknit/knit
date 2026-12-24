---
id: "2026-12.d33r"
slug: a-bluetooth-scan-the-location-rules-silence-is-not-healthy
title: "a Bluetooth scan the location rules silence is not healthy"
date: 2026-12-23
topics: [bluetooth, reliability, android, permissions]
---

# ADR 2026-12.d33r — a Bluetooth scan the location rules silence is not healthy

Status: Accepted (2026-12-23)

**Context:** Two Android 11 phones on 2.15.0 were missing from everyone's mesh and saw nobody (GitHub #72, from
issue #70). Up to API 30 the Bluetooth stack gives a scan no results unless the app holds fine location, the location
app-op allows it at that moment, and the phone's Location switch is on (`GattService` and `Utils.checkCallerHasFineLocation`,
android-10.0.0_r1 and android-11.0.0_r1). The refusal is silent: the scan registers, `startScan` does not throw and
`onScanFailed` never comes. From API 31 `BLUETOOTH_SCAN` with `neverForLocation` exempts Knit.

Two ordinary states end there. An emulator trial on 2026-12-23 counted the stack's own results per app, a debug build
beside a scripted neighbour:

| State | API 30 | API 29 |
| --- | --- | --- |
| Knit opened, then Home | hears | hears |
| Updated or rebooted, Knit not opened | 0 results | hears |
| Location off, Knit on screen | 0 results | 0 results |
| Location back on, or Knit opened | hears | hears |

The second row is ADR 2026-09.535d's residual, which that record gives to Wi-Fi Aware alone: a service started off
screen (`BootReceiver`, ADR 2026-11.f8pg) holds no while-in-use grant on API 30 and later until Knit is opened once. Its
line "Bluetooth carries in the meantime" is true on 31 and 32 and wrong on 30.

Through all of it the plane read `Healthy`: it advertised, took dials, and its scan stayed registered. The user was told
nothing, and `seesNewcomers` read true, so Wi-Fi Aware could go dormant on the word of a deaf scan.

**Decision:** The plane asks the questions the stack asks, and says so when the answer is no.

- A pure policy turns the Location switch and `AppOpsManager.checkOpNoThrow` into `LOCATION_OFF`, `OFF_SCREEN` or
  nothing. On 10 and 11 that call (`unsafeCheckOpNoThrow` under its older name) runs the evaluation the stack's `noteOp`
  runs, and it notes nothing. Nothing is asked
  on API 31 and later. `OFF_SCREEN` is the app-op's answer, never a check on the API level.
- `LOCATION_OFF` reads as a new `TransportHealth.LocationOff`, `OFF_SCREEN` as the existing `ForegroundOnly`. The
  composite ranks `LocationOff` just under `Healthy`: Wi-Fi Aware goes down with the switch, so "turn on Wi-Fi" would
  send the user to the wrong one. The notification, chat header, Your mesh and Diagnostics name the switch, and the chat
  list has a banner that opens it. `ForegroundOnly`'s texts no longer name a radio.
- A blocked window does not count as listening: `seesNewcomers` is false, no Aware candidate is counted missed, and no
  iPhone payload is forgotten for being quiet.
- The scan still starts while blocked, on the settled cadence with no hunt. Withholding it would rest a phone's whole
  discovery on our reading of a vendor's build; a deaf scan costs what it already cost.
- The stack settles the grant once per scan client, at `startScan`. So the end of a block restarts the side channel's
  long scan too, which would otherwise stay deaf until its own restart, up to 25 minutes later.

The alternative a reader reaches for is `ACCESS_BACKGROUND_LOCATION`, which would hear after a reboot unopened. ADR
2026-09.535d refused it for the "Allow all the time" dialog and Play's background-location policy, and this does not
change that. It would not help with the switch either.

This amends two records. ADR 2026-09.535d declined to detect foreground state in the transport; the app-op read is that,
for the scan alone, because here nothing throws and there is no refusal to hold. ADR 2026-09.tss4 keeps
`location/AndroidLocationSource` the one `android.location` importer; the switch's reader in `location/` joins it, and
reads whether the switch is on, never a position.

**Consequences / limits:** A phone updated or rebooted on Android 11 still finds nobody until Knit is opened once. It
now says so. It never dials, so it links only when another phone dials it, and a phone with a smaller id that already
holds a link never does (ADR 2026-09.hj4a). Between two phones in that state nothing links. The reporter's phones
were not examined, so which of the two states they were in is not known. A vendor stack that hears without the grant
would show the notice wrongly; none is known. The Meshtastic and watch scans have the same rule and are not covered.

The trap for the next person: "unblocked" while Knit is on screen proves nothing about the background. The app-op passes
for any app on top, whatever the service holds, so the truth shows one window after Home.

What keeps this true: `ScanAccessTest` (the table, stale reads, nothing asked on API 31), `ScanAccessWiringTest` (the
transport's calls and `MeshModule`'s gate, on their source), `BleSideScanBlockTest` (the owed restart),
`NewcomerWatchTest`, `BleEndOfWindowTest`,
`CompositeMeshTransportTest.healthLocationOffSitsBetweenHealthyAndEveryOtherState` and `RadioWarningTest`.
