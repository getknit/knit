---
id: "2026-12.p57z"
slug: a-pair-holds-a-set-of-dm-sessions
title: "a pair holds a set of DM sessions, and adding one never destroys another"
date: 2026-12-07
topics: [crypto, pfs, recovery, wire, interop]
---

# ADR 2026-12.p57z — a pair holds a set of DM sessions, and adding one never destroys another

Status: Accepted (2026-12-08, the session-set contract's gate 1). Proposed 2026-12-07; the rest of this paragraph is
the proposal as written then. The amendments below record the contract's revisions from 175 on; gate 1's answers and
the earlier revisions land with stage 5's amendment. Nothing is built, no wire byte moves, and no rule below is law
until a model shows it holds (see "What must be shown first") and a knit-pair contract carries it to both platforms.
It would replace, for the pairs that run it, the race, replacement and reset rules of
`docs/FORWARD_SECRECY_RATCHET.md` (FSR) §7 and the re-root rules of the pqxdh contract. Until it is accepted those
stay the law, and fixes to them go on as before.

**What was observed.** Fixing one session-recovery defect keeps surfacing two more. On 2026-12-07 the tracker held
45 issues labelled `crypto`, and about 27 of them, sorted by title, belong to three families: which root a pair is on
(#28, #90 to #92, #174, #179, #184, #189, #244, #251, #252, #357, #392, #395), a re-seal that does not travel
(#131, #171, #259, #260, #325), and handshake state read as consent or as a relay scope (#182, #290, #324, #329, #377,
and #382, #383, #387, #394). 23 fix commits have touched `mesh/crypto/ratchet/` or `IntroSync` since 2026-09-01.
FSR §7 is 220 lines, the pqxdh contract is at revision 43, and `SessionState` carries five fields for one draining root.
These were taken for edge cases, each fixed where it was found. They are one design choice meeting the mesh.

**What is proposed.** A pair holds a small set of sessions instead of one root and one draining root. A frame opens
under any session the phone holds. Which session a phone seals under is recomputed from the set at each seal, never
stored as a decision. The only event that stops a phone sealing under a session is the peer saying it lost its state.
This covers the first family, removes most causes of the second, and leaves the third to its own decisions.

## Why one root per pair keeps failing

- **Two roots for one pair is routine.** A session starts in one frame, with no round trip and no server (FSR §3), so
  both sides can start one at once: crossing intros, crossing resets, crossing post-quantum re-roots, a wipe on one
  side. Custody and the spool then re-serve every era's frames, out of order, for 24 to 48 hours.
- **The engine must pick one root at once, and picking destroys.** `resolveSession` adopts or refuses an init the
  moment it arrives, by node id, by kind and by stamps from two phones' clocks (`RatchetEngine.kt` names a stamp on 28
  lines). An adoption purges receive state and overwrites the one `prevRoot` slot. The choice is made on what has
  arrived so far and can't be undone.
- **Each wrong pick got a repair rule, and the repair rules meet each other.** Rule C moves a race loser back (ADR
  2026-10.4mjm). A refused init is read read-only (ADR 2026-09.pz9g). A floored reset is held and re-opened (ADR
  2026-11.sfms). A second reset keeps the root the first replaced (ADR 2026-10.j67x). A reset the peer would refuse is
  never sent (ADR 2026-09.qerd). Each is right alone. #184 is two of them meeting, and #392 and #395 are the same
  meetings again with a post-quantum init in place of a reset.
- **A side that lost nothing still loses frames.** A phone that adopts another root abandons the one it sealed under,
  so its unacked DMs must be sealed again, and custody keeps the first bytes it stored under an id (ADR 2026-10.dmgw,
  #171, #325).

Signal and Matrix meet simultaneous starts and broken sessions too. Both keep several sessions for a pair, try each on
receive, and never let a new session delete an old one. Neither needs a tie-break between two phones' inits.

## The session set

These are the candidate rules. The model decides whether they stand as written.

1. **A session is one init.** Its id is a short hash of the init's ephemeral key (and of `kct` for a v4 init), which
   both sides compute. It owns its root, its role, its local epochs, its send chain and its receive chains. Receive
   chains are keyed by root already (ADR 2026-10.gcrd).
2. **An init either names a session the phone knows or adds one.** An init whose id is held, or is in the list of
   ids the phone has dropped, changes nothing. Any other init from a pinned peer, on a signed frame, adds a session.
   No stamp decides whether an init is new. Adding a session never changes or removes another.
3. **A frame opens under whichever held session opens it.** A frame that carries an init names its session. One that
   carries none is tried against each held session, at most the cap. Opening a frame never changes which sessions
   exist. Within a session, ADR 2026-09.pz9g's rule stands: only a fresh derivation confirms it or moves its DH base.
4. **A session is pending, live or receive-only.** One the peer started is live when added. One this phone started is
   pending until a frame opens under it by a fresh derivation, and its frames carry the init while it is pending, as
   today. A receive-only session opens frames and seals none.
5. **The send session is a function of the set.** Among live sessions, and pending ones whose init names the peer's
   current prekey: a post-quantum session before a classical one, then a live one before a pending one, then the
   smallest id. With none, the phone starts one. Nothing stores the choice, so nothing can hold a stale one.
6. **Only the peer's declared loss retires a session.** A loss is a `FLAG_RESET` init with an unknown id whose `at`
   is newer than the `at` of every init held from that peer. Both stamps are the peer's, so no two clocks are
   compared. A flagged init older than one already held was overtaken on the way and is added receive-only. Past 48
   hours from the newest held init's arrival nothing older can still be re-served, so any unknown flagged init is a
   loss. On a loss every live session with that peer becomes receive-only, the new session is live, and the phone
   seals its unacked 24 hours again (ADR 2026-10.dmgw) and flushes its group seeds, as a reset does today. A pending
   session of this phone's own stays pending: its init rides every frame, so a peer that lost it adds it again.
7. **A session leaves by age or by the cap, and leaves its id behind.** A receive-only session is dropped 48 hours
   after the last frame that opened under it (`PREV_ROOT_TTL_MS`, twice custody's window). The set holds at most four
   sessions for a peer, the oldest receive-only one going first. A dropped id is remembered for the re-serve window, so
   its init is a no-op if it comes round again.
8. **No rule compares this phone's clock with the peer's.** Rules 6 and 7 read one clock each.

Worked through by hand, not yet by the model:

- **Crossing inits or crossing losses.** Each side holds its own session pending and the peer's live, and seals under
  the peer's. Each answer makes the other session live too. Both sides then hold the same two live sessions and pick
  the smaller id. Nothing was unreadable on the way.
- **#395.** The smaller id no longer keeps its own init because it won. It seals under the larger id's session, which
  is live, and that confirms it. The lock refused only to add the classical init the larger id received.
- **#392.** Both sides start a v4 session on their first DMs. Each DM rides its own init, both sessions are added,
  and both DMs open. Nothing is adopted, so nothing is sealed twice and #325 is not on the path.

## What a reset becomes

- **A wipe or a restore** is the one real reset. The phone that lost its state starts a flagged session, and the peer
  applies rule 6. Its unacked DMs are sealed again, which still has to travel (below).
- **Frames that open under no held session** still count, three distinct ids from a pinned peer, once per six hours
  (ADR 023). The answer is a declared loss of this phone's own. It abandons nothing, so a false one costs an init and
  the peer's re-seal, where today it can cost a dark pair (ADR 024). The era gates that compare two clocks (ADR 026,
  ADR 2026-10.9wvr) lose their purpose for sessions dropped by age, since nothing re-serves that late.
- **A floor is a rate limit and nothing else.** An init refused by the cap or the rate limit is not lost: it rides
  every frame of a pending session, and the sender dropped nothing while it waited. ADR 2026-09.qerd's look-ahead and
  ADR 2026-11.sfms's hold have nothing left to guard against.

## Post-quantum

- **An upgrade adds a v4 session beside the classical one.** Rule 5 moves the sends. The classical session drains
  under rule 7. There is no re-root, so two upgrades can't cross, and `CTL_PQ_ROOT` may have no job left.
- **The downgrade lock stays, as a gate on adding.** A classical init from a peer whose ML-DSA key is pinned adds no
  session. A classical session already held still opens its frames.
- **v4 is unfielded.** ADR 2026-11.d97g's amendment of 2026-12-06 keeps post-quantum off in release builds on both
  platforms, so its race, kind and re-root rules (contract §7 to §9) can still be replaced by a contract revision and
  new vectors. Once a release turns it on, they are fielded law beside FSR §7. This is the reason to decide now.

## What the wire gains

A paired change with knit-ios (`.agents/rules/paired-change.md`), under a knit-pair contract, with vectors
(`vectors/README.md`). Bits and values are taken when it is built.

- **A capability bit** on the profile, so a pair runs these rules only when both sides have them. A phone that sets
  the post-quantum bit sets this one too, so no post-quantum pair ever runs the old rules.
- **Perhaps a flag on the init,** so the receiver knows which rules the sender ran for that session without trusting
  a profile it may hold stale. Whether fielded builds ignore an unknown bit of `RatchetHeader.flags` is not checked.
- **No change to an envelope, a header field or a derivation.** A session is found by trial, not by a tag.
- **A pair with a fielded build keeps FSR §7,** byte for byte and rule for rule, until the wire break retires those
  builds (`docs/NEXT_WIRE_BREAK.md`).

## What it costs and what it leaves

- **Two machines until the wire break.** The engine keeps FSR §7 for older peers beside the set. What it gains is
  that §7 stops growing, and the post-quantum rules never join it.
- **A schema change.** `ratchet_sessions` and the local epochs are keyed by (peer, session). A migration turns the
  root into a live session and `prevRoot` into a receive-only one with its expiry.
- **More held secrets, bounded.** Up to four roots for a peer where there are two, and the local epoch keys of a
  receive-only session for its 48 hours. FSR §9's claim is unchanged in kind, since `prevRoot` is held that long today.
- **Up to four relay scopes for a pair** where there are two (FSR §8). Which sessions export, and where a declared
  loss is posted, need rules that replace ADR 2026-10.j67x's.
- **Handshake state read as consent is not touched.** #290, #377, #382, #383 and #387 concern who added whom and when
  an owed answer is paid (ADR 2026-11.sc3w, ADR 2026-12.ajfq). They need their own decision: consent kept as its own
  state, and owed work recomputed from state instead of from one event.
- **A real loss still needs its re-seal to arrive.** #171 and #325 stand for a peer that wiped. What goes away is
  every re-seal a side that kept its keys made: a lost race, the kind rule, a re-root, rule C.
- **A phone that lost its state over a relay alone** still has only the pair scope to reach its peer (#324, #394).
- **Known edges.** A peer whose clock stepped back across a restore, less than 48 hours after a flagged init of its
  own was accepted, is read as overtaken, and the pair is dark until that window ends. A session dropped at the cap
  whose tail is still re-served can count toward a false declared loss, once per six hours.

**Alternatives.** Fixing each family where it lives (#392's first option) is what has been done since September 2026,
and each fix added a rule the next defect met. Signal's send rule, the session last received on, does not carry over:
custody delivers out of order, so the last frame to arrive is not the newest. A round trip before the first message
ends offline-first DMs (FSR §1). A full Double Ratchet changes how a session advances, not how two sessions collide.
A root taken from the two identity keys alone has no competing inits and no forward secrecy at the start.

## What must be shown first

No guard exists yet. These are the ones the decision waits for and then names:

1. **A model of two phones under these rules alone,** in the pure JVM engine's style, driven by a seeded scheduler
   that reorders, repeats and drops frames inside the re-serve window, wipes either side, and offsets and steps
   either clock. It asserts four properties. A frame sealed under a session both sides have held since their last
   wipe opens. After a wipe, once one frame has crossed each way, each side's send session is held by the other. With
   no further loss both sides come to choose the same session. The set never exceeds its cap, and no re-served init
   adds a session twice.
2. **The lab scenarios of #184, #392 and #395** under `scripts/lab-chaos.sh`, 300 runs each, with `assertConverged`'s
   session oracle changed from "one root" to the second and third properties above.
3. **A count.** The set's rules replace FSR §7's, which the contract and the ported spec would show as text removed.
   If the model needs repair rules of its own to pass, this ADR is rejected and says why.

## Open questions

1. Is the cap four, and are the rate limits today's (one a minute flagged, one an hour not)?
2. Does a frame need a session tag after all, for a precise drop reason, at the cost of a header byte or two that a
   carrier can link?
3. Which session does the LoRa compact DM seal under? It names none and stays classical (ADR 2026-11.d97g, Phase 1b).
4. Is the gate a profile bit alone, or also a bit on the init?
5. Can a pair with a fielded build be run as a set of two with §7's send rule, so that one engine remains?
6. Does the group form's seed transport need anything beyond "flush on a declared loss"?

## Amendment 2026-12-17 — a standing declaration is the only send session (contract revision 175)

Draft, built in `4ef2296a1`, `33cdf677d` and `9f15a6e33`. **Decision:** while this phone's declaration stands it
starts no init but one that replaces it: the 48 h retry, the heuristic past its 6 h floor, the user's on-demand reset
a minute or more after the mint, or the upgrade of a classical declaration toward a peer in the keep set. A prekey
move mints nothing. An on-demand reset inside that minute folds into the standing as one ctl-1 frame under the
declared session (the maintainer, 2026-12-18), and a seal reads the peer's prekeys under the ratchet lock. **Why:**
two declarations from one standing, meeting a crossing one, settled by id order, and the pair could stay split past
the 48 h retry. Measured on both ports' soaks and models, with the fold's window chosen from four variants. Kept true
by `RatchetSessionsStandingTest`, `SessionSetLossTest`, `StandingDeclarationLabTest` and `RatchetSoakSetTest`.

## Amendment 2026-12-17 — a lost database key applies the answered-init record (contract revision 176)

Draft, Android only. **Decision:** after a lost database key, the inits this phone answered within 48 h before the
loss are marked at the first start, before the transport, as a restore marks them (`DatabaseLossMark`,
`MeshManager.markLostKeyIfPending`, `LostDatabaseKey.marks`). **Why:** without the marks, a re-served copy of an
answered init added a session the peer had moved past, and the pair's frames failed until the peer's heuristic
declared. Built with revision 183 in `058d9b5e6`; kept true by `LostDatabaseKeyTest`, `RatchetSessionsSetTest`'s
`revision176…` cases, `MeshManagerTest`'s `aLostDatabaseKey…` cases and `LostDatabaseKeyLabTest`.

## Amendment 2026-12-17 — held receipts persist and are bounded (contract revision 177)

Draft, built in `bf0209285`. **Decision:** a held ✓✓ toward a set peer survives a restart; held ✓✓ are bounded per
author, for authors outside the keep set, and in all; no periodic pass attempts a seal that could be declined toward
an author outside the keep set. A blocked peer receives nothing held. **Why:** both ports kept held ✓✓ in memory only,
so a restart lost them, and an unbounded hold let a peer minting identities grow the heap and the work of every pass.
Kept true by `HeldReceipts`' bounds and `HeldReceiptRepository` (`held_receipts`).

## Amendment 2026-12-18 — the 48 h retry restarts after a clock step back (contract revision 178)

Draft, built in `00084a0ee`. **Decision:** a standing declaration whose stamp is more than the skew bound ahead
restarts its 48 h retry from this phone's corrected clock (`LossRules.retryDue`, `PeerSessions.retryAt`). The retry
never falls due at the step, nor before this phone's clock passes the declared stamp, and the 6 h floor stamped with
the declaration still holds it. **Why:** a phone whose clock ran far ahead when it declared held its retry for as long
as the step; minting at the step instead lost DMs in the model, since the new init was older than the one the peer
held.

## Amendment 2026-12-18 — an on-demand reset outside the keep set is declined (contract revision 179)

Draft, built in `b1343df6d`. **Decision:** the user's on-demand reset toward a peer outside the keep set, or one with
no prekey pinned, is declined: nothing goes and nothing waits. One toward a kept peer this phone isn't ready for is
held, one per peer, and goes once ready; a heard loss, the 48 h retry or the peer's removal drops it
(`HeldOnDemandResets`). **Why:** iOS's build of the one-minute fold (revision 175) asked what such a reset does; the
contract now says, for both ports, instead of leaving it to each caller.

## Amendment 2026-12-18 — what a block hides stays hidden (contract revision 180)

Draft, built in `302a5c6db`. **Decision:** what a block hides stays hidden (`blocked_frames`). ADR 2026-09.bts9's
amendment of the same day carries the detail. **Why:** the maintainer's ruling on both ports' read-only traces.

## Amendment 2026-12-21 — a heard loss leaves owed declarations owed (contract revisions 181 and 182)

Draft, built in `866b1f433` (`LossRules.retireLive` keeps `PeerSessions.owedDeclaration`; `SessionSetLossTest`'s
revision 181 and 182 cases). **Decision:** a heard loss leaves every owed declaration owed, whatever its cause,
including one made while a minted state-loss standing stood; the debt keeps its cause and its stamps and is minted
once this phone is ready. Revision 182 adds, from Android's code, that a lock declaration made while this phone isn't
ready is owed like any other, so it stays owed too. Together they replace revision 7's clearing
(`LossRules.retireLive`). **Why:** a re-served declaration the peer had already ended cleared a debt and left its 6 h
floor with nothing under it, and the pair stranded. The maintainer chose this over keeping the debt by the peer's
stamps: it saves the same DMs on the soak and the model, deletes a rule, and adds no state, at about 5% more
declarations.

## Amendment 2026-12-21 — a lost database key is a state loss toward each answered peer (contract revision 183)

Draft, Android only, built with revision 176 in `058d9b5e6`. **Decision:** it replaces revision 176's "with no
state-loss mark": a lost database key marks a state loss toward each peer its answered record names, save a peer
toward which this phone started a classical session after the loss and the peer confirmed it. Under that loss this
phone's own unconfirmed classical session, a reset the lock refused included, never becomes the declared session; the
loss stays owed and is minted as v4 once the peer is kept and its `pqkeys` are held, never before the accept. A peer
the record doesn't name still declares by the heuristic. **Why:** 176 alone left one order dark, where the peer's ✓✓
arrive before its answered init: the lock refused this phone's classical reset, and that reset's 6 h floor held the
heuristic. A lost key does lose everything toward each record peer, and a state loss skips the floor. Measured on a
scratch build, this rule opened every DM within 21 minutes in every shape; the mark alone, and dropping our own
reset's floor at entry, each left a shape dark; reverting 176 was not chosen, since it lost a DM for good in the
one-DM shape, failed 176's lab and brought back the soak's re-adds. The cost is at most one declaration per record
peer per lost key. Kept true by `RatchetSessionsSetTest`'s `revision183…` cases, `LostDatabaseKeyOrderLabTest`,
`LostDatabaseKeyLabTest` and `SessionSetRepositoryTest`; the v48 schema, unreleased, gains
`SessionSetRestoredEntity.lostKey`.

## Amendment 2026-12-22 — an answered entry stamped ahead ranks as now at the caps (contract revision 184)

Draft. Revision 184 binds both ports: Android built it with 176 and 183 in `058d9b5e6`, and iOS builds it after the
Android handoff. **Decision:** for the answered record's caps (8 per peer, and the total), an entry stamped ahead of
this phone's clock ranks as if stamped now, and of two that rank alike the one written last is kept
(`IdentityKeyStore.boundAnswered`, the record kept in write order). Reading is unchanged: an entry stamped ahead is
kept until the clock passes it by 48 h (§8, revisions 63 and 65). Under a lost key this is §8's one exception to
"never adds one": an entry kept longer can add one declaration, after the accept, toward a peer this phone really
answered. **Why:** both ports kept the newest stamps at the caps, so after this phone's clock ran fast and was
corrected, entries stamped ahead could evict every real answer recorded later, until the clock passed those stamps by
48 h, and cost §13's missing record. What's left: with 7 entries stamped ahead for one peer, only the newest real
answer is sure to be kept until the clock passes them, never weaker than ranking by the stamp alone. Kept true by
`IdentityKeyStoreAnsweredTest`'s `revision184…` cases.

## Amendment 2026-12-27 — stage 5: gate 1, the deletions and the recorded count

Draft. **Gate 1's answers** are recorded in the knit-pair order (`orders/session-set/gate1.md`, "The runs"), and the
contract carries the rules they settled. **The gate predicate** is the contract's §1: a phone runs the set toward a
peer when its own post-quantum is on and the peer's ML-DSA key is pinned here or a v4 init from it has opened here;
membership then outlives the predicate (revision 24). **The dropped `kct`:** a session's id is root-derived
(`SessionId.ofRootTag`, revision 5), and its alias hashes the init's ephemeral alone (`SessionId.ofEphemeral`), so
`kct` enters neither, unlike "A session is one init" above. **What was deleted** is the contract's §9 list: the
pqxdh §8 and §9 arms only a pair in the set reaches (the kind rule, F1 to F4, the owed downgrade reset, the held
restore reset, the re-ask, the race and kind-loss re-seals, the `CTL_PQ_ROOT` re-root), relay-reroot's rules 1 and 2,
and FSR §7's own rules for pairs in the set. An arm a classical pair can reach stays in the frozen §7 engine
(revision 57). **The retired vectors** (revision 186): `vectors/ratchet-v1.json` drops `dmV4.reRoot` and
`dmV4.reRootOverOwnReset`, the `CTL_PQ_ROOT` re-root's transcripts, and the `reRoot` op from `transcriptFormat.pq.ops`;
every other entry is unmoved, `dmV4.v4Opening`, `dmV4.resetTowardPqPeerKeepsEras` (F1's classical case, revision 61)
and the classical `dm.reRootReset` included. `vectors/session-set-v1.json` doesn't move.

**The recorded figures.** The trace vectors are `b1b0db8466bd0060…` (248 traces, 12,917 steps; the 16 traces of
eight new named schedules for a restore's refused classical reset added, none moved), and its 12,765 event and migrate steps replay through the core with 0 mismatches (the file's 152
state-loss markers carry no expectation); committed in `8b0b4fa95`. The 10k sweep was measured at `4f78d1069`: 1,069 failing seeds aged
and 898 with carriers on true time. `8b0b4fa95` changes only named-schedule checks, which seeded runs never read, so
the 10k can't move there. The move from 1,077 and 899 (recorded 2026-12-11) lies in revisions 152 to 184 and was not
bisected; the per-seed churn and the family review of the newly failing seeds are in the build handoff. Every count
here is point-in-time.

**The count,** in gate 1's shape beside its row A (10,000 seeds of 300 actions, non-relay; the relay-only reinstall
class apart):

| Run | P1 | P2 | P3 | P4 | P5 | Relay-only P2 / P3 / P5 |
| --- | --- | --- | --- | --- | --- | --- |
| Gate 1, row A | 3 | 20 | 119 | 8 | 624 | apart |
| Aged, `4f78d1069` | 0 | 13 | 118 | 0 | 319 | 446 / 537 / 169 |
| Control (carriers on true time) | 0 | 15 | 120 | 0 | 137 | 446 / 539 / 173 |

The 300-seed guard fails 28 seeds (P3 3, P5 7; relay-only P2 12, P3 14, P5 4), at its recorded baseline, and the 72
named schedules hold. Kept true by `SessionSetModelTest` (the guard and the named schedules) and
`SessionSetVectorTest` (the file against a regeneration). The model doesn't yet run revision 167's armed re-seal
(`SessionEffect.ArmedReseal`); that follow-up moves these figures.

## Amendment 2026-12-27 — entry by durable evidence, and the §7 arms it makes dead (contract revisions 57, 58, 60, 187 and 189 to 191)

**Draft, for the maintainer.** A peer §1 admits with no set rows (its ML-DSA key pinned here, kept or not, or its §7 row
holding a v4 root the peer started; our own v4 root and a draining previous root don't count; `pqOn()` isn't read)
enters the set at its first signed frame carrying an init of any kind, in that frame's unit and before §3 judges it,
and at its first signed v1 DM dated at or after the pin less the skew allowance. Entry commits with the frame's verdict:
an open's step, or a failure's (the lock's refusal, the heuristic's miss); only a `DUPLICATE` trial blocks it. A
locked peer's signed classical init enters and steps the lock whatever its date (revision 191, which withdrew revision
188's pin-time bound: that bound dropped a genuine classical DM sealed before the pin and first arriving after it, and
declared nothing, so nothing brought it back; a frame already opened is `DUPLICATE`, and the 6 h floor and the 48 h
per-init-id record allow one declaration per kept peer). A pinned stranger's classical init
adds and its v1 DM opens and is delivered, entering it too. An unsigned frame never enters; from an admitted peer its
init reaches FSR §7 only to open under the roots held (`RatchetEngine.OpenContext.heldRootsOnly`: the anchor or the
init that derived the draining previous root), never racing or replacing one, and a classical pair's unsigned path is
unchanged. So no classical init from a peer with a pin or a peer-started v4 root meets §7, and §7's lock, kind rule,
F4 read, owed downgrade reset and one-off `pqkeys` wants are deleted (§9's revision 57: only a set pair reached them).
F1's `CAP_PQ` term, the race re-seal and remnant, F3, sfms, qerd, j67x, rule C, the era gates, `PqRefusedFrames`, the
group-only budget, the restore hold and revision 77's count stay. No wire, vector or schema moves (`dmV4.v4Opening`
stays: it still describes how a v4 session opens, now in the set).

**The group-only budget is drawn at the mint** (revisions 189 and 190, a merge blocker). The lock's step records the owed
declaration and its 6 h floor stamp and takes no token, so a swarm of locked peers this phone can never mint toward (no
`pqkeys` held) no longer drains the budget with declarations that never go out. The token is checked inside the unit of
whichever set seal carries the declaration (a DM, a tick, a seed DM, a re-send's declare-first or the ctl-1 mint),
reserved there under the mutex when that seal mints the lock's debt, and spent once the unit commits or released if it
rolls back, so a rolled-back unit spends nothing and, the reservation counting from the mint on, two units racing the
last token mint once (stricter than revision 190's allowed overshoot, whose bound stands). A unit nested in a caller's
own transaction commits its reservation when it returns, even if the outer transaction later rolls back: accepted, as
it errs to the cap's safe side. Two rules are paired (revision 192): only a lock declaration's mint draws a token, and
a standing's, a state loss's or an on-demand mint draws none, even one that covers a lock's debt; and the periodic pass
mints owed declarations of every kind oldest first, by floor stamp, then by peer id, a debt with no stamp (an unstamped
state loss) first, so in that pass a fork's new debt queues behind an older legitimate one. A trigger (a link coming up,
a fresh pin, a group accept) may mint at once, out of that order (revision 193): a fork with many roster-only identities
can time its link-ups to take each hour's tokens ahead of an older honest lock debt, a known limit no worse than before
revision 189. With the budget empty that seal
goes out unflagged, as with no debt, and the debt stays owed: no DM waits on the budget. The ctl-1 mint's retry is the
existing one (the 60 s pass once a token is free; a restore hold's bounded back-off as for a missing prekey). No refund,
no new clock or timer. A lock's debt is dropped when its peer leaves the keep set. The re-ask (`InboundPipeline`'s ask
again under an adopted root, and the engine flag that fed it) is deleted as unreachable (revision 187: every v4 init
enters the set), so a restore hold's wait ends only at the peer's `pqkeys`, minted in the set;
`pqDowngradeResetDeclined` and `pqGroupOnlyResetRefunded` stay in `metricsJson`, always 0. Kept true by
`RatchetSessionsSetTest`'s entry and budget cases (`ourV4SealAlwaysEntersTheSet` pins the invariant a race by id alone
relies on), `RatchetEnginePqTest`'s held-roots-only cases, `SetEntryByEvidenceLabTest`, `MaliciousForkLabTest`'s
budget cases and
`SetRestoreAnchorLabTest.aRestoredPhonesFirstFrameFromALockedPeerIsAClassicalInit`.

## Amendment 2026-12-29 — a run inside the refund floor owes its session's re-seals a place and one push (contract revisions 196 to 198, 201 and 208)

**Draft, for the maintainer.** A §6 run whose cause would refund but falls inside the peer's 6 h refund floor takes no
refund; it opens a floor debt naming its owed session (`SpoolCopies.openDebt`), with no run stamp; a later floored run
owing the same session keeps the debt and its records, and one owing another session replaces them. While the floor runs,
every re-seal toward the peer sealed under that session is recorded at seal time with its id and signature, whatever
path sealed it (`recordReseals`; at most 100 DMs, each with its newest 4 signatures: once 100 are recorded a new DM is
refused and none is evicted, revision 208), and those entries alone take the session's scope as their freed
place; a recorded copy, held or carried by custody, never an original, may take one push past the 8 there, once per
owed session, until the floor ends, and the place lasts the entry's life. A floor grants an entry at most 4 times, each
a place and one push, so `pushes` reads 12 at most within it (revisions 204 and 205). Each floored run whose debt names
a session counts one of the 4, whether its scope was new to the entry or already an ordinary place, and past 4 a floored
run grants neither a place nor a push (revision 208); a refund clears the count. A refund's grant skips only an entry whose
bonus a floor grant set in the same floor, so a recorded entry no floor grant has reached takes the refund's place
(revisions 206 and 208). While the floor runs that place is
kept for a recorded copy, since the original, served into every scope by custody, otherwise took it first and left the
re-seal refused at 8 pushes (a reading of revision 197's "while the place is unspent", raised with the coordinator). The
record is written right after the seal returns, not inside the seal's own transaction. No refund, clock, timer or
schema change: the debt is a `spool_copies` row under a non-hex relay key. Kept true by `SpoolCopiesTest`'s floor-debt
cases and `ResealCopyCountLabTest`. The radio half stays a known limit (#434, ADR 2026-10.dmgw's 2026-12-29 note).
