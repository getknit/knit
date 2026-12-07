---
id: "2026-12.p57z"
slug: a-pair-holds-a-set-of-dm-sessions
title: "a pair holds a set of DM sessions, and adding one never destroys another"
date: 2026-12-07
topics: [crypto, pfs, recovery, wire, interop]
---

# ADR 2026-12.p57z — a pair holds a set of DM sessions, and adding one never destroys another

Status: Proposed (2026-12-07). Nothing is built, no wire byte moves, and no rule below is law until a model shows it
holds (see "What must be shown first") and a knit-pair contract carries it to both platforms. It would replace, for
the pairs that run it, the race, replacement and reset rules of `docs/FORWARD_SECRECY_RATCHET.md` (FSR) §7 and the
re-root rules of the pqxdh contract. Until it is accepted those stay the law, and fixes to them go on as before.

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
