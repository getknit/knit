---
id: "2026-11.sc3w"
slug: adding-someone-sends-them-a-request-to-add-you-back
title: "Adding someone sends them a request to add you back"
date: 2026-11-29
topics: [contacts, crypto]
---

# ADR 2026-11.sc3w — Adding someone sends them a request to add you back

Status: Accepted (2026-11-29). Phase 1 of 2, paired with knit-ios (Android leads). Amends ADR 042 and ADR 032.

**Amended 2026-12-05 (#387, draft):** "every accept path calls `onAccepted`" now covers a group's acceptance by any route.
The accept watcher (`MeshManager.watchContactAcceptance`) also watches the groups the gate's group clause accepts: the
user's Accept, a contact's first post, our own first write, a DM accept of someone who posted there, a row pinned into a
group already accepted. Its rule is exactly that clause's over the same reads, equal and never wider. A group newly
accepted hands each of its members, departed included, to `onAccepted(member, mayRegister = false)` before anything else
seals on the row. The first snapshot hands over each member of an accepted group whose row we hold as an unanswered
responder. That closes the cost below that a co-member's init opened before the group was accepted waited for their next
frame. The mechanism is in ADR 2026-12.ajfq's amendment of the same date.

**Amended by ADR 2026-12.ajfq (2026-12-04):** "the answer waits for the user" now also holds for three seals B's phone made by itself under the responder row A's intro built. While B is quiet toward A (a responder row B has never sealed on, and A not accepted by this gate's acceptance half), a delivery tick for A's room or group post goes as the cleartext receipt, and an ack of A's seed and a group key request to A wait. The DM ✓✓ and B's own resets still answer (below).

**What was observed.** When A imported B's contact link, B's phone showed nothing until A wrote. Over the radio it
also answered A's intro by itself: `IntroSync.onPeerFrameOpened` sealed B's profile back to any sender whose frame
still carried an X3DH init. So A's profile line turned Connected though B had done nothing. A's DM scope then existed
on both sides, and A had B's name and photo. The same auto-answer meant anyone who had pinned B's profile could, with
one intro, make B hold a confirmed responder session that exported a relay scope (#290), and B's sealed-profile
fan-out sealed B's profile to that session on its next run.

**What changed.**

- **The mark.** `ProfilePayload.contactRequest: Boolean?` (named `"contactRequest"`, compact `ProfileV2` label 11).
  Sealed-only, emitted only as `true`, never on `ProfileContent`, never stored. `IntroSync`'s send seam carries an
  `IntroPurpose`:
  - `REQUEST` is an intro registered because the user added the peer, and every re-send of it. It marks.
  - `ANSWER` is an answer to an init.
  - `BOOTSTRAP` is a commons member's intro.

  Which pending entries are requests is a third settings set, `pending_intro_requests`, written in the same edit as
  `pending_intros` and riding a backup like it. It's a set of its own because a mark inside a `pending_intros` entry
  would fail an older build's parse.
- **The scan adds too.** A `VERIFIED` scan, on Add contact or on the profile, registers the intro and asks for the key,
  as a link import does (`ContactImporter.registerScanned`, `MeshController.importContact`). The person who showed their
  code taps Add instead of scanning back. A scan answered `SELF`, `MISMATCH` or `INVALID` registers nothing.
- **The answer waits for the user.** `IntroSync` answers an init only when the sender isn't blocked and one of three
  things holds. Otherwise the init is owed.
  - The sender's DM is accepted (`Conversations.isAccepted`: accepted, commons accepts included, verified or written to).
  - The sender is a member of an active group we accept. Joining the group was the user's consent toward its roster,
    and a stranger's group, still a request, doesn't count.
  - We have ever sealed to the sender on this session row (`sendEpoch > 0`, the export rule's own predicate). Having
    already revealed ourselves, the answer tells them nothing new.

  The crypto review found the last two as strands of a DM-acceptance-only gate:
  - **A race loser.** Two strangers both initiate (room ticks, the commons sweep). The loser adopts the winner's root
    and held its answer, so the winner stayed unconfirmed on a root only the loser exported. Past the pair scope's
    grace, every DM between them was lost over a relay, Add included.
  - **A co-member's root-only first contact.** It adopts no seed, so nothing acks it, and relay-only members then
    could not read each other.
  - The gate covers every answer the driver gives, on an opened frame and on a pin alike, marked or not.
  - The debt is published before the gate is read, and the accept is written before the hook reads the debt, so a
    racing accept and open answer exactly once.
  - The hook is `IntroSync.onAccepted`, fired by `MeshManager`'s watcher of the accepted and verified sets (on changes,
    never the initial snapshot), and by import, scan and the first DM we write. It answers the owed init. With no debt
    (after a restart) it answers on a responder session we have sealed nothing on under its current root. With no
    session at all (a restore) it registers an intro, but only when a request stood: with no request and no session
    there is no init of theirs to answer, an import or a scan registers its own marked intro, and a commons sighting
    accepts thirty members at once, whose urgent intros would evict the user's own adds.
  - The `want` early return for a confirmed responder (B importing A's link after opening A's intro) is why the hook
    exists.
  - A blocked peer is never registered, and a block withdraws a pending intro. The iOS design pass found a scanned or
    later-blocked peer re-sent a marked intro every 20 h for ever.
- **The request.** A marked `CTL_PROFILE` raises a request in `ContactRequestStore` (the `contact_requests` key) when it
  opens under the active root, with an init, from a sender that isn't us, isn't blocked and whose DM isn't accepted.
  - One per sender, keyed by the init. At most 32 standing (oldest first-seen dropped) and 32 dismissed
    `(sender, init)` pairs. No cooldown and no rate: the caps and Block are the bound.
  - A re-send of the same init changes nothing. A new init replaces a standing request's init silently and keeps its
    first-seen time, and a notification goes only where none stood, since a modified client can mint an init per frame.
    Past the cap, a request whose init was replaced is evicted first. Without that, identities that re-mint inits would
    stay newest and push every honest request out; the security review found this.
  - A copy opened under a drained root or as a stale init's remnant records nothing. A reinstalled sender's old
    custodied intro would otherwise replace the live request and key a Dismiss on a dead init.
  - It clears on accept and on block. A requester's peer row is kept from the stranger sweep.
  - Message Requests shows one row per sender: the request alone, or the sender's thread marked "Added you".
    - Add is Accept.
    - Dismiss forgets the init; a thread row's Delete dismisses too.
    - Block is today's Block.
  - It counts once in the coalesced requests notification and in the chat list's badge.
- **The photo.** A sealed profile from a sender whose DM isn't accepted keeps the row's photo as it stands: neither the
  advertised hash nor the shown one moves, and nothing is wanted. The iOS security pass found the tell: a sealed copy
  alone can name a hash, and B's want for it tells the sender the intro opened here. The cleartext profile's photo still
  lands by its own path, and the sealed one comes with the first sealed profile after Add. Request rows draw the face
  the cleartext path adopted, as message-request rows always did (ADR 2026-11.qu98 holds attachments, not faces).
- **The scope (#290, for intros).** `RatchetSessions.exportedRoots()` drops a responder session we have never sealed
  on (`!weAreInitiator && sendEpoch == 0`) while its peer's DM isn't accepted.
  - Acceptance is read outside the ratchet lock, once per export for every such session (`exportsQuiet` takes the set),
    so a flood of intros costs one snapshot, not one each.
  - The flag is part of the scope view, so the first seal emits `rootChanges`. An accept emits through
    `exportPolicyChanged`.
  - Everything that reads the export follows: the scope table, the sealed-profile fan-out, the anchors and the
    scope-config peers.
  - The crypto design pass caught a per-root test (`sendChainKey == null`) deadlocking. A stranger whose DM we had acked
    resets while relay-only. We adopt the reset, go quiet and drop the new scope, so their DMs, whose ✓✓ would end it,
    never arrive. `sendEpoch` is monotone across re-roots, so a peer we have already revealed ourselves to keeps its
    scope.
- **The copy.** Add contact and the profile's waiting line say what each case does:
  - near (Bluetooth or Wi-Fi, directly or through other phones), they get a request to add you back;
  - far apart, send them your link too.

  The waiting line never says the request was seen, and the copy promising LoRa reach is gone, since an intro never
  rides LoRa (ADR 042's amendment).

**The alternative a reader reaches for first: a new ctl or frame type for the request.** The intro is already a
`CTL_PROFILE` every build opens, and its init is what the request is keyed by. A separate frame would only name the
first, ride beside it, and need its own custody and LoRa rules. A capability bit would only spare the mark toward old
builds, which ignore the key or label anyway.

**Why gate the answer rather than the session.** B must still open the intro: that's how its presentation reaches B's
row and the request's name. Opening builds the responder session, and the X3DH is the work knit-ios #28 records. What B
must not do is speak. The held answer and the narrowed export are what keep A from learning that B received it.

**What it costs.**

- **An old Android build's one-sided add shows a new B nothing.** Its intro is unmarked and gets no answer, so its
  waiting line never turns Connected until B adds A another way. Its copy already tells its user that B has to add them
  back. Its DMs still arrive as message requests, and their ✓✓ confirm A.
- **A pending intro never expires.** A one-sided add stays pending, re-sent every 20 h and holding a slot and A's pair
  scope, until B adds A or eight newer adds evict it. That was already so at a distance; now it is so nearby too, where
  the auto-answer used to settle it. Eight such adds also fill `wantIfRoom`, so the commons member sweep registers
  nothing until one settles.
- **A stranger near B can raise a request** with a free identity. Only the caps and Block bound it, and B still does the
  X3DH work of opening it (knit-ios #28).
- **#290's DM half stays.** A stranger's DM is acked with a sealed ✓✓ through `sealAnswer`, a send on the session, so the
  session exports from then on, and the fan-out seals our profile to it. Closing that needs an ack that isn't a seal, or
  a fan-out gate of its own, out of this change. ADR 2026-12.ajfq closed the same leak for the seals B's phone makes by itself (room and group ticks,
  seed acks, key requests and seed DMs); the DM ✓✓ stays open.
- **One recovery path still answers an unaccepted sender.** A session reset this phone seals by itself is not gated by
  acceptance, and it confirms the sender like an answer would. Open on both platforms, tracked privately.
- **(Closed by the 2026-12-05 amendment, #387.) A co-member's init that opens before the group is accepted waits for their next frame.** The accept watcher reads DM
  ids only, so a group becoming accepted later (the user's Accept, or a known peer's first post) answers no held init
  of its members. The debt is paid when that member next seals anything to us or its profile re-pins. That is a delay,
  not a strand: over a relay alone their seeds wait for it. Follow-up: answer the members of a group whose acceptance
  moves.
- **A first-contact device trial is owed.** It needs fresh identities on two phones, and no lab Pixel may be wiped.

Regression: `IntroSyncTest` (purpose, gate, hook, block), `ContactRequestStoreTest`,
`InboundPipelineTest`'s contact-request cases, `RatchetSessionsExportTest`'s never-sealed cases, `ScopeRegistryTest`,
`MessageRequestsViewModelTest`, `ContactImporterTest`, `GoldenVectorTest` (`messageContentProfileContactRequest`,
`messageContentV2ProfileContactRequest`; no vector moved) and `OneSidedAddLabTest` (radio add, accept, dismiss, scan).

## Companion change for knit-ios

Knit for iOS mirrors this field for field (contract `one-sided-adds`):

- the field (label 11, read whether or not labels 9 and 10 are);
- the intro driver's send half (lifting ADR tpr5's deferral);
- the gate, and the accept hook (iOS has no commons; its no-session `want` is ungated where Android's waits for a
  standing request);
- the request store and its caps, and the new-init rule;
- the active-root rule and the block rule;
- the sealed-photo tell (iOS records the hash and wants it on accept);
- the fan-out narrowing on the same never-sealed predicate;
- the copy.

iOS draws request rows without a photo, which is stricter than Android. Its emitted vector, Carol's first-contact intro
to Bob, is opened by `IosEmittedVectorTest` as a Bob with no contact for Carol: the field reads `true`, a request is
recorded, and no answer goes.
