---
id: "2026-10.dmgw"
slug: a-reset-s-re-seal-goes-out-twice
title: "A reset's re-seal goes out twice, the second past the routers' dedup window"
date: 2026-10-16
topics: [crypto, custody]
---

# ADR 2026-10.dmgw — A reset's re-seal goes out twice, the second past the routers' dedup window

Status: Accepted (2026-10-16)

**What was observed.** GitLab #171, found reading the code while porting the ratchet to knit-ios and pinned
there on three engines in a line. When a peer's `CTL_SESSION_RESET` commits, `MeshManager.resealRecentDmsTo`
re-seals our unacked DMs of the last 24 h under the fresh session and floods each under its **original** id and
`sentAt` (FSR §7). Its KDoc said this "puts recoverable copies back on the mesh". It does not, behind a relay:

- `MeshRouter.handleInbound` drops any id its `SeenSet` saw in the last `SeenSet.DEFAULT_TTL_MS` (10 min), and
  `SeenSet.add` never refreshes a duplicate's stamp, so the window runs from first sight.
- Only the recipient that failed to open the frame lets one more copy past its router (`SeenSet.reopen`).
- Every custody keeps the first bytes it stored under an id (`ForwardSync.onSeen` returns at `store.has`), the
  reset peer's own included, and digests compare ids, so no later exchange carries the re-seal.

So a peer two hops away, behind relay R, never reads the DMs that crossed R within ten minutes before its reset —
which for a heuristic reset are exactly the three whose failures fired it, and after a restore everything we sent
in the ten minutes before the restored phone came back behind a relay. Its later frames open under the new
session, so nothing fires another reset. `RestoreLabTest` linked the pair directly, the one case that worked.

**What changed.** The re-seal goes out twice. `resealRecentDmsTo` records, per peer and in memory, the ids it
re-seals — before the first copy leaves, so anyone who sees a copy sees the pass owed — with `dueAt = now +
ResetReseal.SECOND_PASS_MS` (`SeenSet.DEFAULT_TTL_MS` + 60 s, tied so they move together); a later reset of the same
peer replaces the entry. The 60 s re-offer tick (`MeshManager.reofferToNeighbors`, its first step, outside the
link-set guards) drains each due entry once: it removes it, then re-seals only the recorded ids `unackedDmsTo` still
returns — not one acked since, not a DM sent after the reset. The second pass records nothing, so it cannot re-arm.
Clock-driven, not a `delay`: the router's `SeenSet` reads the same injected clock, and a lab clock jump moves
decisions, never schedulers. Any sight of the id a relay had before the reset is then over eleven minutes old, so
the second copy crosses it. Sender-local, no wire change.

Alternatives:

- *Let a router pass one copy per window whose signature differs* (as `SeenSet.reopen` does for the recipient and
  `FrameKey` for the link plane). A change on every relay that helps only once the relays have upgraded, and it
  lets any sender buy each relay one extra forward per id per window. Custody still keeps the originals.
- *Re-seal under a fresh frame id*, the original inside the sealed content for the receiver's exists-gate. A wire
  change (`docs/NEXT_WIRE_BREAK.md`), and an older receiver would show the DM twice.
- *Correct the docs and accept the limit* — done too (the re-seal's KDoc, `SeenSet.reopen`'s, the `reopenFrame`
  rationale in `InboundPipeline`, FSR §7), but on its own it leaves the traced case lost.

**What it costs.** One more seal (one chain key) and one flood per DM still unacked about eleven minutes after a
reset, once per reset; a further reset inside the window replaces the pending pass rather than adding one. On a
peer that already read the first copy but whose ✓✓ has not reached us, the exists-gate stops the second before
decrypt and re-acks it, leaving one chain index unread there: a skipped key only if a later frame of that epoch
opens, and one that opens no stored ciphertext, since every custodian kept the original. If that peer deleted the
DM in the meantime, nothing tombstones it, so the second copy opens on its fresh index and the message comes back
once; the first pass had the same exposure for seconds, this widens it to eleven minutes. What it does not cover: a
peer reachable live at neither pass still misses those DMs, since custody serves only the original bytes; a relay
that first sees the original *after* the reset (a custody pull from a neighbour inside the window) starts its own
window then, which can cover the second pass too, and only the router or wire alternatives above would close
that; and the pending pass lives in memory, so a process restart inside the window loses it. The trap:
never let the second pass record an entry of its own (a re-seal loop that burns a key per DM every eleven minutes),
and never move the drain under `neighbors.isNotEmpty()` or onto a `delay`. Regression:
`MeshManagerTest.aResetsResealGoesOutOnceMoreAfterTheDedupWindow`, `RestoreLabTest`'s relayed-restore scenarios.

## Amendment 2026-10-29 — the second pass's re-ack is bounded per era (ADR 2026-10.8hn6)

"What it costs" says that on a peer that already read the first copy but whose ✓✓ has not reached us, the exists-gate
stops the second copy and re-acks it. It still stops it before decrypt. It no longer always re-acks: a re-delivered DM
draws a new sealed receipt only in a new era, when the receipt the peer sealed for it has left the peer's own custody,
or once the receipt is older than its re-arm floor (15 min, doubling). The reset this ADR re-seals for is a new era,
so the first copy past it still earns one receipt under the new root. The second pass, eleven minutes later, finds
that receipt held, in the same era and inside its floor, and seals nothing. Off LoRa, the second pass now buys one
receipt in all at such a peer, where it used to buy two.

## Amendment 2026-11-18 — a reopened id stays unmarked until it opens

Status: Draft (2026-11-18), GitLab #347. Node-local: no wire, vector, schema or iOS change.

**What was observed.** `SeenSet.reopen` removed the mark of a DM we could not open, once per id per window, and the
next copy the router admitted took the mark again. A copy of the original that reached the phone that reset in the ten
minutes before the second pass (a neighbour's flood, a carrier answering our digest once our own copy was evicted, a
spool) failed with its own reopen refused, and its mark dropped the second pass as seen. Every custody then held the
originals, the digests agreed, and the DM never showed. `RestoreLabTest` had met it as a flake (9b0527769) and was
deflaked, not fixed. #347 has the rest.

**The rule.** A reopened id stays unmarked until a copy of it opens.

- `reopen(id, sender)` keeps its refusals (a live mark, once per id per window judged from the last reopen's time) and
  leaves a guard: the sender, the reopen's time, and a count of tries per signature. `SeenSet.guardFor` reads it while
  it is unsettled and younger than `REOPEN_GUARD_MS` (two windows and two minutes, 22 min: it outlasts the second pass,
  which can leave up to a window after the failure), and `add` refuses a guarded id.
- `MeshRouter.handleGuarded` meets a copy of a guarded id ahead of the meter and the mark. Only the guarded sender's
  signed DM to us is delivered (`InboundPipeline.signedBySender`, which counts, asks and parks nothing); anything else is
  `DropReason.REOPENED_UNVERIFIED`. A verified copy is delivered whatever its bytes, up to `REOPEN_TRIES` (3)
  deliveries per signature, a signature's count refilling a window after its first try (`SeenSet.spendTry`); past that
  it is `REOPENED_SPENT`. At most `REOPEN_KEYS` (8) signatures are counted per id, the least recently tried evicted, so
  a new one always passes. A guarded delivery is never marked, relayed or counted as an overhear
  (`MeshMetrics.Snapshot.Frames.framesReopenedDelivered`). Copies of one id take turns on a per-id `Mutex`, so two
  re-seals never open at once, and one that waited past the settle reads the id as marked and dedups.
- The pipeline's `settleReopened(id, sender)` (`MeshRouter.settle`, `SeenSet.settle`) marks the id and settles the guard
  in one step, keeping its time, so a stale copy failing beside the one that opened is still refused its reopen inside
  the window. It settles only a guard naming that sender. It runs when a DM's step commits (the decrypt path and
  `ratchetOnly`), on each true answer of the exists-gate and on a row another sender holds. Never on `DUPLICATE`: a new
  era's frame can meet an old era's row (#135).
- The guard table holds `REOPENED_MAX` (1,024) ids, sized for a restore's backlog (custody's `DEFAULT_MAX_ROWS`, 1,000).
  A full table drops a guard that no longer guards first (lapsed or settled, oldest first), and only then the newest
  live guard of the sender holding the most, so one sender's reopens evict its own (`SeenSet.makeRoom`). An evicted
  live guard leaves its id unmarked, and the next copy that fails re-arms it.
- `persistWithInlineAcks` takes a row its own sender already holds, written by a sibling signed copy, as it takes
  another sender's: the step and the inline acks commit, the row is not saved again, and nothing is shown or acked
  twice when two re-seals open together.
- If the guard lapses with the DM still unopened, the next copy is marked, fails and re-arms it, as every id did before.

**Why each alternative strands the DM.**

- *A guard of one window.* The second pass leaves eleven minutes after the first, and the first can leave up to a
  window after the failure; a copy after a ten-minute guard marks the id inside the second pass's window again.
- *Release the guard on any verified signature.* A stale genuine re-seal (an earlier reset's pass, or `RESEND_OWN`)
  verifies and does not open, and releasing on it is the old strand with one more step.
- *Drop a copy whose bytes equal the one that failed* (#347's option 1). The same bytes can open later: a follow-up can
  carry its reset's init and arrive ahead of the reset (ADR 2026-11.sfms), the 60-min incidental floor can end by time
  alone, and a peek can race a commit.
- *A fixed cap of three per signature.* A follow-up met four times before its reset is adopted would be refused for the
  rest of the guard, a DM the old rule delivered once the mark lapsed. The cap refills instead, so every copy the old
  rule admitted at any point in the window still gets through.
- *Evict guards oldest first.* An honest restore's backlog, or one sender's many failures, would push out the guards
  of every other sender's DMs.

**What it costs.** For a reopened id, one signature verify per copy, and a delivery and a ratchet peek for at most
three copies per signature per window, inside 22 minutes; a guard holds eight signature counts, in a table of 1,024
ids. A full table costs one scan per new reopen. A DM refused before persist (a blocked sender, moderation) keeps its
guard to the lapse and pays that bound. On Bluetooth, `LinkCrossings` still withholds a same-signature repeat on one
link for a window. Regression: `SeenSetTest`'s guard and eviction cases, `MeshRouterTest`'s guarded cases (an evicted
guard among them), `RestoreLabTest.aCopyOfTheOriginalBetweenThePassesNeverCostsTheRestoredNodeTheSecondPass` (red
before this amendment), its twin and its two-custodian cases,
`ResetOverRelayLabTest.aFollowUpAheadOfItsResetOpensAfterItsSignatureHasMetTheGuardFourTimes`, and
`MaliciousForkLabTest.aFloodOfReopensFromOnePinnedIdentityNeverCostsAnotherSendersDmItsSecondPass`.

## Amendment 2026-12-07 — a re-seal also reaches the relay (relay-reroot rule 3)

Status: Accepted with the paired change `relay-reroot` (knit-next #392 and #325; the relay-reroot contract §3, revisions 3
to 7). No wire, vector or schema change. It binds every DM re-seal, classical too, so it reaches release builds.

**What was observed.** Every re-seal only floods, and every custody keeps the first bytes under an id, the re-sealer's own
included, so `ScopeSync` pushes the original and never the re-seal. A peer that only a relay reaches never gets it. #325
met it after a restore; #392 met it on a crossing of post-quantum re-roots, where the winner's re-seal of its own first
DM was the only copy its peer could open.

**What changed.**

- **Every re-seal is also held by the spool plane** (`ScopeSync.onReseal`, `ResealHold`): the race-loss and keep
  re-seal, the reset arm's, this ADR's second pass, and the kind rule's. Never the first flight of a DM that waited for a
  key. In memory, per peer and frame id, newest bytes winning, each tagged with the DM scope its sealing root derives, read
  from the ratchet right after the seal and never from the scope table.
- **A held re-seal is folded as held** into the live DM scope whose id equals its tag (never a retiring, pair or
  commons scope), while inside `sentAt` plus the scope's TTL. It is pushed when a listing lacks it, through the same
  frame-set rule, dead-on-arrival guard and size bound as custody's frames, and every push is accounted (§9.6), so once
  it leaves the hold it folds as accounted and is never pulled back. Spec C-4.4-19.
- **It leaves the hold** when the session's root moves past its tag, when its row is acked or no longer exists (a read
  that fails keeps it and pushes nothing that round), at `sentAt` plus the TTL, or under the bounds: 400 per peer, and
  1,024 entries or 8 MiB overall, entries some relay already took evicted first.
- **The seal memo is keyed by scope, frame id and signature**, so the original and its re-seal are two blobs; a re-seal
  custody also holds collapses into one blob by blob id, and the fold never XORs a pair out.
- **The receiver accounts a copy whose id custody holds under other bytes** (C-9.6-1, compared byte for byte). A CHAT
  copy to us that the router did not admit, with no message row and no copy of these exact bytes in custody (none at all
  included), is released and pulled again once past `SeenSet.DEFAULT_TTL_MS` and a tick, so a re-seal pulled inside the
  dedup window opens once with its ordinary receipt; a second copy still not admitted is accounted in memory (C-9.6-5).
- **A restart** loses the in-memory hold, so a transient settings key (`spool_reseal_marks`, message ids only, never
  backed up, wiped at sign-out) marks each held re-seal until every relay of its placement took the newest bytes. At the
  first start of a process, each marked DM still unacked and within 48 h that the hold does not hold is re-sealed once
  more, and a mark is re-sealed at start at most once ever. A mesh stop and start inside one process is no restart, and
  nothing is held or marked with no relay worker or no root tag. The cost is at most one extra re-seal per process death
  between a re-seal and its push.

**Why not the alternatives** (#325's options). Letting custody replace a frame's bytes when its author re-seals it changes
every holder's keep-first rule and needs a forgery guard; a re-seal under a new frame id shows the DM twice to a peer
that opened the original. Persisting the held bytes would carry a root that may have moved since, which is #325's own
shape, and needs a schema change.

**What it costs.** One more blob per re-seal in the peer's DM scope (a scope keeps 400 frames), one ack read and one
row-existence read per held peer per round, and the bounds above. A peer that already opened the original pays one
exists-gate re-ack per pulled re-seal past its window, as a flooded re-seal costs. Regression: `ResealHoldTest`,
`ScopeSyncTest`'s re-seal cases, `ResealOverRelayLabTest`, `RestoreOverRelayLabTest`'s #325 case (un-ignored), and
`PqSessionLabTest`'s relay-only crossings.

## Amendment 2026-12-27 — in the session set the second pass rides each §6 run

A pair in the DM session set (ADR 2026-12.p57z; the knit-pair contract `session-set` §6) re-seals on a declared loss
only, as one run over every unacked DM under the send session, in batches gated on the peer's ✓✓. This ADR's second
pass rides each batch, and keeps every id whose latest copy went out within custody's TTL plus 5 min (contract
revision 69); the reset-triggered re-seal itself doesn't run for such a pair. Classical pairs keep this ADR as
written, in FSR §7's frozen engine. Kept true by `ResealRunsTest` and the session-set lab cases.

## Amendment 2026-12-29 — every re-seal is held for the link (#434)

Status: Draft (2026-12-29), for the maintainer. Replaces this ADR's note of the same date, which recorded the gap as a
known limit (the session-set contract's revision 196). Sender-local: no wire, vector or custody change. It binds every DM
re-seal, classical too, so it reaches release builds. The iOS half is filed as a knit-ios issue.

**What was observed.** A re-seal goes out live at its two passes only, and every custody keeps the first bytes under an id,
so a contact that neither pass reaches (both lost on the air, or Bluetooth off across both) is served only the original,
sealed under the session its loss took, and reads the DM only after another loss draws another re-seal. Seen on the
2026-12-28 device trial; `ResealCopyCountLabTest.aReSealBothPassesOfWhichMissedThePeerReachesItOnTheRadio` pinned it.
The relay half was already covered (the 2026-12-07 amendment); the radio had nothing.

**What changed.**

- **Every re-seal is held** (`MeshManager.reseal` → `holdForLink`, `HeldReseals`, the `held_reseals` table, DB v49):
  the newest re-seal of each DM to a peer, its signed bytes verbatim, whether or not a relay is set up, persisted so a
  restart keeps it. A write replaces the row only when it is newer, by the envelope's `sentAt`, then this phone's seal
  order drawn right after the seal: two re-seals of one id can finish out of order. Never a first flight.
- **It is sent point to point** while the peer is linked: at the link-up, after the profile push and before custody's
  digest, and on the 60 s tick. In custody's form, `relay` true (a `relay = false` CHAT to its recipient reads as the
  sealed tick, and custody would not take it), with its hop spent (`ttl = hops`), so the addressee delivers and custodies
  it and floods nothing.
- **It is held by session first**: a write replaces the row when the row's session has moved and the copy's has not,
  and a copy whose session has moved never displaces one whose session holds, given the peer's session read just before
  the write (a failed read leaves the stamp and seal order alone to decide). The seal order's start is read before the
  seal, so its draw after the seal never waits. Without this, a tick's copy under the root a reset just ended could
  outrank the reset's own (a classical peer's copies all carry the written time) and be dropped, leaving nothing held.
- **It is due** when it never went on a link (the flood is no attempt), when a link came up since its last send and that
  send is at least `SeenSet.DEFAULT_TTL_MS` old, or when its back-off ran out: `ResetReseal.SECOND_PASS_MS`, doubling per
  send, to 3 h. Once per link-up is too often on Wi-Fi Aware, which links many times an hour, and gives a Bluetooth link
  that stays up for days no second try; a retry inside the routers' window is a duplicate the far router, and the link's
  crossing memo, drop. At most 50 a peer a look, oldest seal first.
- **It leaves** when its DM is ticked or its row is gone (the repository drops the row with a delete); when the session it
  was sealed under can no longer be sent on at our side — a set peer's live or our own pending session
  (`RatchetSessions.sendableRootTags`, narrower than `heldRootTags`), a classical peer's current root (a copy, or a root,
  with no tag keeps until ack or expiry); 48 h past its envelope's own `sentAt`; when the peer is in `blockedNodeIds`
  (read before every send, for every peer), out of the set or outside the keep set; and under the bounds, 400 a peer and
  1,024 copies or 8 MiB overall, the largest holder losing its oldest seal first. A read that fails keeps that peer's
  copies and sends nothing that look.

**Why the session rule is narrow.** After we hear the peer's loss, a copy sealed under the session it lost can't open
there, and every such copy it meets counts toward another declared loss (`LossRules`' undecryptable count): a remedy that
would manufacture its own evidence. A copy sent at a link-up before we hear the peer's newest loss is sealed under the
session that loss took, and it **can** add ids to the peer's undecryptable count: custody no longer serves an id past
its 24 h or once its quota evicted it, so the held copy may be the only frame of that id the peer meets, and the peer
clears its list at each declaration, so an id custody re-served before is new to it again. The link-up send stays: a
Wi-Fi Aware link can close before the next tick, which would lose the very case this fix exists for. The accepted cost is
at most one extra declaration per 6 h (the peer's heuristic floor), never a loop: hearing that loss makes its session
receive-only here, and every copy under it leaves at the next look (A1), so the copies that fed the count stop. A
classical peer has no such list of sessions: its only guard is ADR 026's era gate, so a copy is counted there only
while its stamp is younger than the sender's clock lead over the peer's (a copy past that reads as from before the era).
The cost is the same, at most one extra reset per 6 h, and the copies leave when we adopt the peer's reset and our root
moves past theirs.

**Alternatives.** Once per link-up (the issue's first idea), for the reasons above. In memory, as the relay hold is: a
restart between the passes and the link loses it, and with no relay set up nothing marks it either (the maintainer's
call: store the copies). Letting custody replace a frame's bytes when its author re-seals it changes every holder's
keep-first rule and needs a forgery guard (the 2026-12-07 amendment's reasoning).

**What it costs.** One row per unacked re-sealed DM (about a kilobyte), one ack and one row read per held peer per tick,
and a send per copy per link-up or back-off step while it is unacked. A peer that already opened the original pays one
exists-gate re-ack per copy past its window, as a flooded re-seal costs.

**What it leaves.** A contact that comes back only behind another phone, never linked to us nor on a relay, still misses
the copy: closing that needs custody's keep-first rule changed on every carrier. Re-sent edits have the same gap for
classical pairs (#434 item 2). Regression: `HeldResealsTest`, `MeshManagerTest.aHeldResealGoesToItsLinkedPeerVerbatimWithItsHopSpentUntilTheTick`,
`KnitDatabaseMigrationTest`'s 48 → 49 case, `ResealCopyCountLabTest.aReSealBothPassesOfWhichMissedThePeerReachesItOnTheRadio`
(un-ignored, red without the hold) and `HeldResealLabTest`.
