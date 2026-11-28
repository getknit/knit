---
id: "2026-11.p76f"
slug: a-restart-keeps-the-spool-s-accounted-set
title: "A restart keeps the spool's accounted set, except what may open later"
date: 2026-11-26
topics: [spool, custody, crypto]
---

# ADR 2026-11.p76f — A restart keeps the spool's accounted set, except what may open later

Status: Accepted (2026-11-26). Amends ADR 062 (the set "dies with the process") and ADR 2026-09.y5f3 (the acker
re-pulls its own tick once after a restart). Completes the restart half that ADR 2026-11.b9q8 left out.

## What was observed

ADR 062 kept §9.6's accounted set in memory, which C-9.6-4 allows. It priced a restart at "one band, once". On
2026-11-25 that band was 352 pulls on the Pixel 9 and 487 on the Pixel 8 after one restart each:

- Every pull went back through `MeshRouter.handleInbound`, which relays at delivery whether custody keeps the frame or
  not. An old profile was re-offered on BLE 3 s after connecting.
- The re-pulls were also what fed ADR 2026-11.b9q8's false LoRa cover.
- Within one process the set already stops the repeat. The restart was the only re-pull left.

## What changed

**The set is kept for DM and pair scopes.** `ScopeSync` writes it to `SpoolAccountedLedger`, the `spool_accounted`
table (schema v41, `BackupTables.TRANSIENT`).

- **Keyed per spool and scope**, as §9.6 says, so one spool cannot hide another's blobs. The spool is named by a hash of
  its canonical URL with the `?k=` token stripped (`SpoolAccountedLedger.spoolKey`). The URL and the token never reach
  the disk.
- **Only the blob id is stored.** Its digest contribution is recomputed on load, so a bad row can never fold a value the
  spool does not.
- **Ids come only from the in-memory set's own writers**, so a spool cannot plant one:
  - a blob that opened, passed `canCarry` and was delivered;
  - our own direct push.
- **Writes are queued and land after the delivery they record.** A worker flushes the queue in one transaction:
  - at the end of a heal round;
  - after an event;
  - after a direct push.

  A write lost to a crash costs one re-pull, today's cost. A lost delete leaves an extra fold, which mismatches, lists
  and prunes.
- **On disk, a prune or a bound eviction deletes only the ids it removed**, so the trim never runs ahead of a pinned
  bound.
- **Loading is per scope, at first adoption.** Rows load once a process but go to a worker only when their scope first
  enters its table. A table derived before the ratchet roots load has no DM scope, and seeding then would lose them.
- **What deletes a scope's rows:**
  - a scope that leaves a table the worker had adopted it in;
  - expiry: our clock at accounting plus the scope's TTL, swept at load and on every reconcile. Expiry also takes the
    rows of a removed relay, of a scope gone while the app was down, and of the last scope leaving (an empty table is
    as likely a derivation that has not seen the roots).

Three kinds of blob stay in memory only.

**A copy the router did not admit.** `MeshRouter.handleInbound` now says whether it admitted the copy it was handed and
ran it to the end. A copy it dropped as a duplicate says nothing about whether the frame under its id was ever opened,
for two reasons found in review:

- the copy that won the dedup may have been another sender's junk under the same cleartext id, which fails
  verification and leaves the real frame unopened (the security-reviewer; it widened #301);
- a radio twin may still be decrypting, so a failure it is about to record is not there yet (the crypto-reviewer).

So only an admitted copy's own open decides. This costs a frame first re-pulled inside the process, which the dedup
always drops, one re-pull at the next restart. The router admits that one, and its open then decides.

**A frame whose open may succeed later** (`InboundPipeline.mayOpenLater`, the crypto-reviewer's design pass). A frame
in the 24–48 h band is dead on arrival in every node's custody, so the spool holds the only copy left. Examples:

- A group frame pulled before its seed (`GROUP_RATCHET_NO_KEY`). Custody refused it, so `replayCustodiedGroupFrames`
  never sees it.
- A DM behind a floored reset.

The restart re-pull was the only second delivery such a frame could get, so it keeps that. `ScopeSync` reads the
predicate right after `deliver` returns, and the id stays accounted in memory, so nothing re-pulls it inside the
process.

**A commons.** Every commons blob is accounted (C-7.4-9), and a leave deletes the room's posts. A row that outlived the
leave would make a rejoin read converged with its history gone, and a leave can happen without the worker seeing it:

- a relay removed with the room on it;
- the last scope going;
- the app dying before the next reconcile.

A room's TTL is hours, and a restart re-pulls it as before.

**The alternatives:**

- *Persist everything.* That loses the band frames above for good. Nobody re-seals a group message, so the loss would
  be silent.
- *Drop persistence and keep ADR 062's cost.* That keeps the burst and the radio flood after every restart.
- *Account only frames that opened*, and leave failed opens out of the set entirely. That re-pulls them on every
  reconnect, the exact loop ADR 062 closed.
- *Persist a deduped copy when no failure is on record* for its id. The record is keyed by an id anyone can claim, and it
  misses a twin still decrypting, so both ways to lose a band frame stayed open.
- *A long-lived memo of verified (id, sender) pairs* to vouch for a deduped copy. It saves the one restart re-pull, but
  it needs a day-long memory window, and a flood can flush it.

## What it costs

- **A future-dated or over-quota frame** that custody refused while it was still live is now accounted until it leaves
  the listing. The restart was its only accidental retry. ADR 062's numbers (748 `RATCHET_DUPLICATE`, 81
  `EPOCH_GONE`, 1 `AEAD_FAIL` across 830 band re-deliveries) say such retries almost never land, and on the bridge plane
  the frame is in custody nowhere anyway.
- **Each band frame still costs one restart re-pull.** It is the first restart after custody aged the frame out, not every
  restart while the spool still lists it, as before.
- **A key that later arrives within the same process** does not re-pull a band frame that `mayOpenLater` named. It waits
  for the next restart, as before this change.
- **A scope removed while the set's table was empty** keeps its rows until they expire, at most the scope's TTL.

Kept true by:

- `ScopeSyncTest`:
  - `a band blob accounted before a restart is not pulled again after it`, with its negative control in the same test;
  - `a frame that may open later stays out of the ledger, so a restart pulls it once more`;
  - `a copy the router dropped as a duplicate stays out of the ledger, so a restart pulls it once more`;
  - `an accounted blob the spool expires leaves the ledger with it`;
  - `a scope's accounted rows go when it leaves the table, never because a table lacks it yet`.
- `CommonsSyncTest.a commons is never written to the accounted ledger, so a restart pulls the room again`.
- `RoomSpoolAccountedLedgerTest` and `KnitDatabaseMigrationTest`'s 40 → 41 case.
- `SpoolBandLabTest` (#367), each failing when every pulled id is written:
  - `aGroupFramePulledAheadOfItsSeedOpensOnTheRestartsRePull`: a band group frame pulled before its seed keeps no
    row, and after a restart and the seed, the re-pull opens it;
  - `aDmIdSquattedAheadOfTheSpoolPullOpensOnTheRestartsRePull`: a band DM whose id a fork squatted on the radio
    first keeps no row, and the re-pull after a restart opens it.

## Amended by ADR 2026-11.jkmw (2026-11-26)

A blob custody kept at delivery is accounted once custody drops it, with the ledger expiry its delivery earned by the
rule above. The ledger now loads at the top of `reconcile`, under its lock: an event's reconcile at startup used to adopt
the DM scope before the supervisor's load, and that process never took the scope's stored ids. The lab scenario for a band DM across a restart is now
`SpoolBandLabTest.aRestartDoesNotPullBackWhatTheRelayAlreadyGaveIt`.
