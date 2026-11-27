---
id: "2026-11.jkmw"
slug: a-blob-custody-held-when-it-arrived-is-accounted-once-custody-drops-it
title: "A blob custody held when it arrived is accounted once custody drops it"
date: 2026-11-26
topics: [spool, custody]
---

# ADR 2026-11.jkmw — A blob custody held when it arrived is accounted once custody drops it

Status: Accepted (2026-11-26). Fixes #366. Amends ADR 062 ("ask the store" now asks for a live row) and ADR
2026-11.p76f.

## What was observed

Issue #366 was filed as a lab stall: after `LabClock.advance(25 h)`, a node's spool pull seemed never to return,
and no heal round followed. That reading came from debug lines that did not name the node, with two nodes on one
spool. Tagged by node, the same scenario showed no stall at all:

- every pull was answered;
- a timed round ran every second;
- Bob's DM scope listed on every round, wanted nothing and accounted nothing, so it never converged.

Two gaps in §9.6, and a 25 h jump puts every frame in both:

- **`store.has` counts an expired row.** `ForwardRepository.has` is a bare `EXISTS` with no expiry filter, and an
  expired row stays until the custody sweep, which runs at startup and on the 15 min heartbeat. Every other custody
  read is live-filtered (`ForwardDao`'s KDoc), so such a row is in no fold, ours or the spool's. A blob pulled back
  inside that window was neither held nor accounted: 7 of Bob's 9 after the jump.
- **A frame custody kept at delivery, and later dropped, is never met by C-9.6-1.** `accepted`, the per-connection
  claim guard, keeps a delivered blob out of the pull set for the rest of the connection. When custody ages the frame
  out at 24 h, the spool still lists it for another day, and nothing re-asks the store: 2 of Bob's 9, which had
  arrived as live events.

Either way, the scope lists on every tick (60 s on a phone) until the next reconnect. A full scope's listing is up to
`maxFrames` (400) ids. On a phone this happens:

- when a relay connection outlives a frame's 24 h, on a stable network;
- for any band frame pulled between its 24 h mark and the next custody sweep.

The restart scenario that exposed these found one more, in p76f itself. An event's reconcile
(`ScopeSync.onScopeTableChanged`, which the ratchet roots fire as they load at startup) ran beside the supervisor's
`loadAccounted` and adopted the DM scope before the ledger was read. A scope takes its stored ids only when it enters a
worker's table, so the restarted process never folded them and pulled the whole band again. `loadUploads` (ADR
2026-11.b9q8) had the same race, which left the first rounds after a start without the own-upload check.

## What changed

- **C-9.6-1 asks custody for the live row:** `ForwardStore.frame(id, now)`, the rule `liveFrames` folds by, in place
  of `has`.
- **A blob delivered on this connection whose frame custody kept goes in a memo**, `ScopeSync`'s `custodied`, keyed by
  blob id. Each entry holds the frame's id and the ledger expiry its delivery earned, computed then by p76f's rule:
  admitted, and not `mayOpenLater`. The memo is bounded at 512 per scope, like `accepted`, and cleared with it.
- **Each listing round accounts a memo entry** (`accountAgedOut`) when all of these hold:
  - the spool still lists it;
  - the round's local view lacks it;
  - it is not accounted already;
  - custody no longer holds its frame live.

  The last check is asked of the store at that moment, so a frame a racing event has only just stored stays out.
- **The ledgers load at the top of `reconcile`, under its lock**, so whichever reconcile runs first reads them before
  any worker exists or adopts a table.

The alternatives:

- *Live-filter `ForwardRepository.has` itself.* `ForwardSync.onSeen` short-circuits on it, and what `has`
  means is custody's contract, not the spool's. The spool needed its own question answered.
- *Release the claim once custody holds the frame*, so the aged-out frame is pulled again and C-9.6-1 meets it. That
  costs a pull per frame and reopens the event/pull double delivery `accepted` exists to stop.
- *Account straight from `accepted`.* That set also holds a claim in flight on the pump, taken before validation, so a
  garbage event racing a round could be accounted. The memo holds only finished deliveries that custody kept.

## What it costs

- **A restart empties the memo.** A frame that ages out after one is not in `accepted` either, so the round pulls it
  once and C-9.6-1 meets it. That is the one restart re-pull p76f already prices.
- **A frame custody evicted for quota mid-connection is accounted the same way.** ADR 062 meant quota to be covered.
- **A frame custody holds but the scope's local view lacks** (one the scope's push set does not take) stays
  unaccounted, as before.

Kept true by:

- `ScopeSyncTest`:
  - `a band blob pulled before custody sweeps its expired row is accounted all the same`;
  - `a delivered frame that ages out of custody mid-connection is accounted without a pull`;
  - `a reconcile an event starts before the ledger has loaded still hands the scope its stored ids`.
- `SpoolBandLabTest.aRestartDoesNotPullBackWhatTheRelayAlreadyGaveIt`: the band settles after the jump, a restart
  pulls back nothing the ledger kept, and both nodes converge.
