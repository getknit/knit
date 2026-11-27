---
id: "2026-11.b9q8"
slug: our-own-upload-is-not-the-peer-s-presence
title: "Our own upload is not the peer's presence, and a route needs live evidence"
date: 2026-11-25
topics: [spool, lora, mesh]
---

# ADR 2026-11.b9q8 — Our own upload is not the peer's presence, and a route needs live evidence

Status: Accepted (2026-11-25). Amends ADR 2026-09.2ajk (the spool's evidence rule) and ADR 2026-09.y5f3 (what feeds
the LoRa cover and `AckSync`'s spool route).

## What was observed

A LoRa trial on 2026-11-25. The Pixel 8 and the Pixel 9 kept compact DMs to the Pixel 7 off the air as covered by the
Internet relay (`StaleAtSend.INTERNET`, the developer view's "held"). The Pixel 7 had its relays off, and its logcat,
back to 11-20, shows no spool connection at all. On both phones the P7 scope's `peerSeenAt` was stamped about 12 s
after each relay dial, which is the first heal round, after every app restart that day (14:47, 15:03, 21:32). The
Pixel 9 held a DM from its 15:03 restart until relays were switched off on it at 15:15:33. The next log line was
`lora resend … (cover lapsed)`, and the board acked it within a second.

The cause has four parts, each harmless alone:

1. The §4.4 frame-set rule (`ScopeFrames.eligibleForDm`) lets a phone push the **peer's own** frames into their pair
   scope: the peer's profiles (ADR 022) and its DMs to us. A scope whose peer never connects still fills with blobs
   that peer wrote, and this phone uploaded every one of them.
2. `ScopeSync.notePeerPresence` stamped the peer present for any accepted blob the peer wrote that passed
   `isPresenceEvidence`. It never asked who uploaded the blob.
3. The §9.6 accounted set is in memory (C-9.6-4 permits that), and custody sheds frames by quota, supersede and TTL.
   So a restart, or a sweep of a frame we had pushed, re-pulls our own uploads. After 21:32 the Pixel 9 pulled 352
   blobs, 105 of them in the P7 scope, and the Pixel 8 pulled 487.
4. A profile counts as evidence for 13 h (`PRESENCE_PROFILE_MS`), stamped with our clock. Re-pulling the 11:47 profile
   covered the P7 for 15 min after every reconnect until 00:47.

The same stamp feeds every `spoolPresentPeers` reader: the presence dot, Profile details, Diagnostics, Wear status and
`CallReach`. All of them told the user the P7 was reachable over the relay.

## What changed

**A blob we uploaded is never the peer's presence.** `pushMissing` records each peer-written blob in a persisted ledger
(`SpoolUploadLedger`, the `spool_uploads` table, schema v40) **before** the push goes out, and takes the entry back
only on a definite per-blob refusal. A socket that dies after the spool stored the blob therefore still leaves the
record. `notePeerPresence` returns early for a blob in the ledger. The ledger is keyed by scope, not by spool: we push
to every spool, so an id we pushed anywhere says nothing about the peer wherever it is pulled. Only ids this phone
sealed itself are written, so neither a spool nor a peer can write one. A wrong entry costs one true presence signal,
which is the safe direction, because a cover holds DMs off the air. Entries expire with the scope's TTL, swept on every reconcile with the relays on or off, and a scope that leaves a table
this process derived takes its rows. A table derived before the ratchet roots load lacks scopes it is not yet told about,
and must not forget their uploads; an empty table forgets nothing, so the rows of a last contact removed go by
expiry.
The table is in the encrypted database because a scope id is still a fact about a relationship, and it is never in a
backup (`BackupTables.TRANSIENT`).

**A route needs live evidence.** Each scope now carries two stamps. `peerSeenAt` keeps ADR 2026-09.2ajk's rule for
the presence dot and its readers. `peerLiveAt` (`isRouteEvidence`) counts only:

- a live `event` for a blob new to us (not in custody and not accounted). The spool fans an event out to every
  subscriber except its uploader, and never fans out a duplicate (S-7.2-7), so its author pushed it this moment. A
  blob that is already ours can only be a replay. An event stamps our clock.
- any other frame under 15 min old, profiles included. It stamps `min(now, sentAt)`, so the cover counts from the
  evidence, not from the fetch.

`ScopeSync.presentPeers` (`spoolRoutePeers`) reads `peerLiveAt`. That makes it what the LoRa cover
(`coveredByInternet`), `AckSync`'s spool route and `ReadSync`'s quick spool push act on. `castCovers` and the UI keep
`peerSeenAt`. Both evidence predicates now refuse a `sentAt` past custody's skew window (`MAX_FUTURE_SKEW_MS`): a
future stamp read as fresh for as long as anything served it.

**What the alternatives were.**

- *Only events are evidence.* The spool's uploader exclusion attributes events exactly, with nothing persisted. But it
  drops every pull, including a DM the peer pushed five minutes before we connected. It would also take a live idle
  peer off the presence dot after each of our reconnects, which reverses 2ajk for the reader.
- *A frame "new to us" (`SeenSet`) is the peer's upload.* That set is in memory and bounded, and the trigger here was
  the restart that empties it.
- *Persist the accounted set and stop there.* That cuts the restart re-pull. It does not cover a frame custody swept
  after we pushed it, which is never accounted, so it gets pulled back once whatever the set holds.

## What it costs

- **Reconnect cover is gone.** A peer that is on the relay but idle is no longer covered for the 15 min after we
  reconnect: its pulled profile is too old to be route evidence. A DM to it in that window rides both the air and the
  spool. That is bounded by what the user writes, and the lora-reviewer's design pass judged it the safe direction.
- **A peer whose frame we pushed first loses that frame as evidence.** If the peer uploads the same frame later, the
  deterministic seal gives it the same id and the push is a duplicate. That costs one true signal, never a delivery.
- **The upgrade window.** Blobs a build without the ledger uploaded are not in it, so each can stamp once more when it is
  pulled back, for at most the scope's 48 h TTL after install.
- **Presence is still never a gate.** The ledger check, like the age rule before it, wraps only the bookkeeping.
  Decode, delivery, custody and the onward relay of a re-pulled blob are unchanged (2ajk's trap).

The restart re-pull itself, persisting the §9.6 accounted set as C-9.6-4 permits, is left out of this decision. It
changes what a restart re-delivers in the 24–48 h band and needs its own review: ADR 2026-11.p76f.

Kept true by `ScopeSyncTest`:

- `a peer frame this phone uploaded and pulled back after a restart is not that peer's presence`, with its negative
  control `without the uploads ledger the same re-pull reads as presence`;
- `a pulled profile hours old reaches the presence dot but never a route`;
- `a peer profile pushed while this phone listens is a route whatever its publish stamp`;
- `a held frame a spool fans out again is not a live upload`;
- `a pulled frame covers from its own stamp, not from the fetch`.

Also by `FramePresenceTest.aRouteNeedsAFreshFrameOrALiveUpload` and `aFrameFromTheFutureIsNoEvidence`,
`KnitDatabaseMigrationTest`'s 39 → 40 case, and the field case in the lab:
`RoomTickPlanesLabTest.aContactWhoNeverDialledARelayIsNotCoveredByOurOwnUploadsOfHisFrames`. It fails with the ledger
check removed.

## Amended by ADR 2026-11.jkmw (2026-11-26)

`loadUploads` runs at the top of `reconcile`, under its lock, rather than beside it in the supervisor: an event's
reconcile at startup could create a worker before the ledger was read, and its first rounds had no own-upload check.
