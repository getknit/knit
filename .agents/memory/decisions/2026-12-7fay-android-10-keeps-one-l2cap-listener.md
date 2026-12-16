---
id: "2026-12.7fay"
slug: android-10-keeps-one-l2cap-listener
title: "Android 10 keeps one L2CAP listener, parked and never churned"
date: 2026-12-15
topics: [ble, bluetooth, privacy]
---

# ADR 2026-12.7fay — Android 10 keeps one L2CAP listener, parked and never churned

Status: Draft (2026-12-15), accepted once its device trial passes. Amends ADR 2026-11.xp6d ("A fresh PSM per rotation")
on Android 10. GitHub #70.

**Context:** a user with Qualcomm Xiaomi phones on Android 10 and 11 reported that Knit stops other apps' Bluetooth.
Reproduced 2026-12-15 with 2.14.0 on an API 29 emulator image over a real nRF52840 controller. Android 10's
`btsock_l2cap_free_l` (`btif_sock_l2cap.cc`) skips `BTA_JvL2capStopServer` for an LE CoC server socket, so every closed
listener keeps one of 15 LE channel slots (`BLE_MAX_L2CAP_CLIENTS`), one of 30 GAP handles, a security record and a JV
`sec_id`, the last shared with RFCOMM, until the Bluetooth process restarts. xp6d's rotation opens and closes 0–15
throwaways and retires the old listener, every 15 minutes, on in release since 2.13.0. What followed:

- after about 12 opens `listenUsingInsecureL2capChannel` throws `Error: -1`, and any app's RFCOMM connect ends in 0 ms
  (`sec_id=0`);
- Knit's own dials end in 1–2 ms, each closing GAP handle 0, and a listener that accepts one client cannot listen again;
- a bring-up whose opens all fail airs nothing for the rest of the session, while the plane's health reads Healthy.

With blinding off, and on 2.12.1, none of it. AOSP fixed the skip in `android-11.0.0_r1`, Qualcomm's fork in
December 2019.

**Android 11 is not affected, on the evidence so far.** The reporter named it too, and that half is unreproduced. Both
stock AOSP 11 and Qualcomm's Android 11 branch carry the fix. A OnePlus 7T (Qualcomm msmnile, Android 11, 2021-10 patch)
ran 2.14.0 through 289 listener opens in one Bluetooth process: none was refused, no `sec_id=0` was logged, and RFCOMM
connects paged normally throughout. Qualcomm builds between December 2019 and July 2020 also reused a closed socket's id
at once, so a late close could release the listener that took it; whether any Android 11 phone still runs such a base is
unknown.

**Decision:** keep blinding on Android 10, with one listener that is never churned (the maintainer, 2026-12-15).

- **One seam.** `ListenerPolicy.LAST_KEEPING_SDK` is 29: Android 10 is a no-churn stack, and Android 11 and later rotate
  the PSM as xp6d says. Keeping a PSM costs unlinkability, so a version joins on evidence; widening it is that one line.
- **A rotation keeps the live listener**: a new tag and new sets at the same PSM, no throwaways, nothing retired. It is
  not counted as `PSM_KEPT`, which still means that the stack refused a listen. A clear bring-up follows the same rule.
- **A teardown parks it, never closes it**: `stop()`, the adapter off, and `STATE_ON`'s stale-handle teardown. The
  adapter's off is no evidence that the stack went: Location's Bluetooth scanning keeps the process up. The accept loop's
  end is the only evidence. Each listener has one loop for life, launched where it opens.
- **Parked is a state of the listener, not the start fence's.** The loop reads it after `accept()` returns. A parked
  client is closed unread and unanswered, and its ACL gets a stop's arm (ADR 2026-10.b8yf), once per address a pause, at
  most 8 addresses. Only `PsmRotation.rotate` takes a listener back, called inside `AdvertWriter.install`'s prepare or the
  fenced raise, so nothing stale un-parks a stopped plane's.
- **A listener that died is replaced on a budget.** Two throws of `accept()` in a row end it (Java's also throws on one
  bad client descriptor). Successful re-opens come 60 s after the last open, then 120, 240 and 480 s, and then none until
  the adapter comes on. One that lived 6 hours gives a re-open back, so listeners lost now and then over a long uptime
  never spend it. One that died parked costs none of it. Failed opens leak nothing and count for nothing.
- **Its advert goes dark at once** (`AdvertWriter.silence`) and the slot turn stops, on Android 10. A PSM nobody
  answers fails every dial that reads it, and a responder that sights this phone refuses the lonely dial (ADR 2026-09.hj4a)
  that would link the pair. Unsighted, this phone is admitted.
- **A dark advert reads as dark.** `AdvertWriter.airing` is what `…debug.ADVERT` (form and PSM null, the epoch kept as
  a count), `bt state` (`psm=0`) and a key change ask, since the last snapshot outlives the advert. Where the PSM is kept,
  `bt state` prints it rather than `psm=rotating`.
- **A failed open spends no tag, on every version.** The tag is still chosen first: its mark's write may not run under the
  writer's lock, where the listener opens. A tag no set carried goes back (`TagSchedule.giveBack`), and the next try in
  that slot under that key airs it.
- **No listener is retried on every version** (`ListenerKeeper`, on `advertLoop`): 10 s after the failure, doubling to
  5 min on the elapsed clock, at once on a heal, 2.5 s after a death. Health has one writer (`ListenerHealth`), which
  reads Degraded while the plane is up with nothing to advertise.

Rejected: turning blinding off on Android 10 (the node id on the air again), closing at the adapter's off (the
process may outlive it), and probing the stack at run time (the probe is the leak).

**Consequences / limits:**

- The fixed PSM links one tag to the next for a scanner on Android 10, across a pause too. This is the accepted
  cost: bytes 21–22 are one of 128 values, so it identifies in a small crowd.
- A stopped plane's listener still answers at its PSM: a dialer that kept it connects and is closed at once.
- Each death of Knit's process, and each listener the stack kills, can cost a slot until the Bluetooth process restarts.
- With the re-opens spent the plane stays Degraded, dialing but not findable, until Bluetooth is switched off and on with
  Knit running. **A switch made while Knit is paused is not seen** once the budget is spent: the state receiver is
  unregistered at stop, Android offers no count or time of the adapter's last start, and with no listener parked there is
  no accept loop to end and tell. The budget then stays spent until the next switch Knit sees, or its process restarts.
- Left alone: on Android 11 and later a listener that dies under a standing advert waits for the next rotation, and under
  a clear advert stays dead; the adapter-off body runs outside the start fence and can finish after the on body.
- Emulator trial, 2026-12-15/16, the nRF52840 rig: on API 29 this change kept one listener per Bluetooth process through
  10 pauses, 3 app restarts, 6 adapter toggles (3 with Location's Bluetooth scanning on), one killed Bluetooth process and
  two slot rotations; no open was refused and another app's RFCOMM connect reached the controller at every check. With Knit
  stopped, 100 opens and closes there gave 12 listeners and 88 refusals; API 30 (stock AOSP, 2021-08 patch) gave 100 and
  none, and 2.14.0 blinded on it without a refusal.
- Owed: the same on an Android 10 phone with a Qualcomm controller. No emulator controller has a classic radio.

Guards: `ListenerPolicyTest` (the versions, the budget), `PsmRotationTest` (Android 11 and later unchanged),
`KeptListenerTest` (one open and no close across rotations, stops and adapter cycles; one loop per listener; parked
clients refused; a death before, during and after the take-back; retries blinded and clear), `ListenerKeeperTest` (the
back-off, the settle, the health), `AdvertWriterTest` and `AdvertDiagTest` (the dark advert) and `TagScheduleTest` (a tag
handed back). `BluetoothMeshTransport` has no JVM rig: `ListenerWiringTest` pins its calls and their order on the source.
