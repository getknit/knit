# The spool protocol

**Scoped, blinded store-and-forward relays for Knit's Internet plane.**

|                    |                                                                                                                                                                         |
|--------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Protocol version   | 1                                                                                                                                                                       |
| Status             | Normative. Implemented and shipping (see Appendix A)                                                                                                                    |
| This revision      | 2026-12-07                                                                                                                                                              |
| Decision record    | ADR 019 (+ M4/M5/M6 amendments, ADR 020, ADR 021, ADR 042, ADR 062); §7.4: ADR 2026-09.wx8e, ADR 2026-10.xhfr, ADR 2026-10.wqu2, ADR 2026-10.dn2a; §7.6–§7.7: knit-spool ADR 2026-10.bxsg, knit-spool ADR 2026-10.h6pt, knit-spool ADR 2026-10.3wdy, knit-spool ADR 2026-10.zprp, ADR 2026-10.pfzn, knit-spool ADR 2026-10.u5f4; §7.8: ADR 2026-10.97vs, knit-spool ADR 2026-10.2q49; §4.4 `pqkeys`: ADR 2026-11.d97g, knit-ios ADR 2026-12.w2fp                                                                                                              |
| Client reference   | `mesh/crypto/scope/` (`ScopeCrypto`, `SpoolPow`), `mesh/spool/` (`SpoolRecords`, `ScopeFrames`, `ScopeAttachments`, `GroupRootPolicy`, `ScopeRegistry`, `ScopeSync`)    |
| Spool reference    | [`knit-spool`](https://github.com/getknit/knit-spool) (AGPL-3.0, separate repository) + its conformance suite                                                           |
| Executable anchors | `ScopeCryptoTest`, `ScopeVectorTest`, `SpoolPowTest`, `SpoolRecordsTest`, `ScopeAttachmentsTest`, `ScopeFramesTest`, `GroupRootPolicyTest`, `AttachmentDeferPolicyTest` |

Both implementations implement *this file*, not each other. §13's vectors are the anchor tests'
pinned
constants, verbatim; change one and you change the other in the same commit.

## 0. How to read this document

### 0.1 Normative language

The key words MUST, MUST NOT, SHOULD, SHOULD NOT and MAY carry their RFC 2119 / RFC 8174 meanings
when
capitalised. Lowercase uses of those words are prose.

### 0.2 Requirement identifiers

Every normative statement carries a stable identifier so a conformance suite, a bug report or a code
comment can cite one line rather than a paragraph. Identifiers are append-only: a retired
requirement
keeps its number and is marked withdrawn.

| Prefix | Applies to                       |
|--------|----------------------------------|
| `S-`   | A spool implementation           |
| `C-`   | A member (client) implementation |
| `B-`   | Both                             |

### 0.3 Rationale is not normative

Blocks introduced by **Why.** explain a decision. They bind nobody. Everything else in a numbered
section is either a requirement or a definition.

### 0.4 Audience tags

Section headings carry `[Spool]`, `[Client]` or `[Both]`. A relay implementer needs no crypto at
all:
a spool never decrypts anything, so the entire key schedule is `[Client]`.

## 1. Overview [Both]

### 1.1 Purpose

Knit is an offline mesh messenger, and radio proximity is the product. This protocol extends
*existing*
conversations across the Internet when no radio path exists. It is a continuity layer for contacts
already made over the mesh, by QR, or by exchanging a **contact card** out of band (§3.5 — two people
who hold each other's card can meet at a spool before any session exists). It is not a discovery
network, not an account system and not a server in the sense that word usually implies: nothing here
finds a stranger, and nothing here is registered.

### 1.2 The moving parts

A **scope** is one conversation's Internet presence, either a DM pair or a group. Members derive its
id
and keys from secrets they already share (§3). Nothing about a scope is registered anywhere.

A **frame** is the mesh's frozen custody unit, `signed` + `sig` (ADR 005). A **blob** is one frame,
AEAD-encrypted under scope keys (§4) and addressed by the hash of its own ciphertext.

A **spool** is a small store-and-forward daemon (yarn waits on a spool). Per scope it holds a
bounded
set of blobs plus a digest over that set (§6), streams new arrivals to connected subscribers, and
heals
divergence by digest anti-entropy (§9). This is the delay-tolerant custody model the mesh already
runs,
scoped per conversation and blinded.

An **attachment** is the image bytes a frame references rather than carries: a second object class
on
the same scope, sealed and chunked (§4.5), stored under a per-scope byte quota (§6.5), and fetched
on
demand by whoever holds the referencing frame (§9.5). It sits outside the frame digest on purpose,
for
the reason §6.5 gives.

Two structural facts follow from the shape:

- Spools never talk to each other. A scope names several spools; every member pushes to and pulls
  from
  all of them, so **the client union is the federation**. A fresh or wiped spool is refilled by any
  one
  member, and no spool is load-bearing.
- A frame pulled from a spool re-enters the local mesh through the ordinary re-serve path (§9.4), so
  one
  Internet-connected member bridges a whole radio island in both directions with no new delivery
  semantics.

### 1.3 The trade, stated as loudly as the ratchet docs state theirs

A spool is a custody peer that can never read what it custodies. It learns opaque scope ids, blob
sizes
and timings, and subscriber IPs. It never learns node ids, content, rosters or delivery facts.
Content
moderation is impossible by construction, which is the privacy story and the abuse story at once,
and
§6.4's quotas and proof of work are the entire toolkit that remains. Spools are cattle: losing one
loses
nothing a member cannot refill.

### 1.4 Non-goals in v1

- Carrying the plaintext Nearby broadcast room (proximity semantic, spam surface). The **commons** (§7.4)
  is not that room: it is a keyed room on a spool, private to whoever holds its invite, added on 2026-09-12; a
  spool may run several since 2026-10-24.
- Contact discovery, or any server-side identity. (A pair that already holds each other's identity —
  from a card exchanged out of band — may rendezvous, §3.5; a spool still learns no identity from it.)
- Spool-to-spool federation.
- Resistance to a global passive network observer. Tor optionally covers the IP edge; padding is
  future
  study (§11).

## 2. Conventions and encodings [Both]

| ID        | Requirement                                                                                                                                      |
|-----------|--------------------------------------------------------------------------------------------------------------------------------------------------|
| **B-2-1** | CBOR uses definite-length encoding only.                                                                                                         |
| **B-2-2** | Unknown map keys MUST be ignored on decode.                                                                                                      |
| **B-2-3** | Fields equal to their declared default MUST be omitted on encode.                                                                                |
| **B-2-4** | Map keys are the short field names given in §7.                                                                                                  |
| **B-2-5** | Every `ByteArray`-valued field, including byte-array list elements, MUST encode as a CBOR byte string (major type 2), never as an integer array. |
| **B-2-6** | Scope ids and blob ids are raw 32-byte strings on the wire. Lowercase hex is the display form in logs, diagnostics and this document.            |
| **B-2-7** | Digests are raw 8-byte big-endian byte strings, never CBOR integers.                                                                             |

Notation used in derivations:

- `u32be(n)` and `u64be(n)` are unsigned big-endian, 4 and 8 bytes.
- `‖` is concatenation; `A[i…j)` is a half-open byte range.
- The KDF is HKDF-SHA256 (RFC 5869) with salt = 32 zero bytes and `L` as stated per derivation. Info
  strings are the ASCII label concatenated with a context: `label ‖ context`.
- The AEAD is AES-256-GCM with a 12-byte nonce and a 128-bit tag.
- The hash is SHA-256 everywhere: blob ids, the seal's synthetic nonce input, proof of work.

| ID        | Requirement                                                                                                                                                                                                                                    |
|-----------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **B-2-8** | Labels live under `knit/scope/v1/…` (key plane) and `knit/spool/v1/…` (transport plane). These namespaces are disjoint from the app's `knit/dm/v2/…` and `knit/group/v1/…`, and no derivation here may cross-derive with the message ratchets. |
| **B-2-9** | Context strings use the house pipe separator, ASCII `0x7C`.                                                                                                                                                                                    |

> **Why B-2-7.** A high-bit digest carried as an integer drags every implementation into
> signed-integer
> encoding questions. A byte string has one representation.
>
> **Why B-2-9.** `|` cannot occur in a 26-character base32 node id or in a `g-`-prefixed hex group
> id, so
> delimited fields cannot alias each other.

## 3. Scopes and keys [Client]

### 3.1 DM scopes

The input is the pair's **pairwiseRoot**: the stable per-session export secret both sides derive
from the
DM ratchet (`docs/FORWARD_SECRECY_RATCHET.md` §8, `HKDF(sessionRoot, "knit/dm/v2/export/root")`).
With
`idLow`/`idHigh` the two node ids sorted lexicographically:

```
ctx      = UTF8(idLow ‖ "|" ‖ idHigh ‖ "|")
scopeId  = HKDF(ikm = pairwiseRoot, info = "knit/scope/v1/dm/id"  ‖ ctx, L = 32)
sealOkm  = HKDF(ikm = pairwiseRoot, info = "knit/scope/v1/seal"   ‖ ctx, L = 64)
sealKey  = sealOkm[0…32)        nonceKey = sealOkm[32…64)
```

| ID          | Requirement                                                                                                                                  |
|-------------|----------------------------------------------------------------------------------------------------------------------------------------------|
| **C-3.1-1** | A DM scope follows the *active session*. A session replacement yields a new pairwiseRoot and therefore a new scope.                          |
| **C-3.1-2** | The retiring scope stays derivable from the retiring root for the ratchet's 48 h drain window, during which a member MAY keep it subscribed. |
| **C-3.1-3** | A retiring scope MUST be drained but never refilled: a member MUST NOT seal fresh frames into it, except as C-3.1-5 allows.                  |
| **C-3.1-4** | A member derives DM scopes from **confirmed** sessions only, with one exception: while its **own reset** is unanswered — the session it minted to replace a root it held, still carrying the reset's init — it SHOULD keep the replaced root's scope subscribed as retiring and SHOULD also derive the new root's scope, both for as long as the replaced root's drain window is open. Past the window, and for every other unconfirmed session (a first-contact init, a reset that replaced no root and has no armed anchor of C-3.1-6), it derives none. |
| **C-3.1-5** | Into the retiring scope C-3.1-4 keeps, a member MAY seal exactly one frame class: its own reset to the scope's peer — the `chat` whose ratchet header carries `FLAG_RESET` and the init of that unanswered reset. It MUST stop the moment the session confirms. Nothing else, its other frames on the same session included, refills the scope. A reset of its own that is no longer the unanswered one — a reset it lost a race on, or one a later reset superseded — it MUST NOT seal into any DM scope, live or retiring: a peer that has confirmed would adopt it as a replacement. |
| **C-3.1-6** | A member's own backup MAY carry, per DM peer whose session was confirmed, that session's live DM scope id and seal keys (its **anchor**), never the pairwiseRoot nor any ratchet state. It SHOULD carry anchors only for peers its person accepted and has not blocked. After restoring that backup, while its own flagged reset to the peer minted since the restore is unanswered, and for at most `restoreAnchorWindow` (§12) from the restore, it SHOULD keep the anchor subscribed as the retiring scope of C-3.1-4 and derive the new root's scope, exactly as for a root it replaced, and SHOULD send that reset again, carrying the same init, often enough that a copy outlives the spool's retention until the peer answers. A reset of its own that supersedes that one inherits the anchor; the member SHOULD bound how often it supersedes it for a peer that never answers. C-3.1-5 governs the anchor unchanged. It MUST NOT use an anchor otherwise, and MUST drop it the moment the session confirms. |
| **C-3.1-7** | Between peers in the DM session set (ADR 2026-12.p57z; the knit-pair contract `session-set` §11), every session a member holds with the peer exports its own DM scope, derived from that session's root as above, and the member subscribes to each, up to the cap. A frame that carries an init goes to every held session's scope, its own included. When a relay caps a member's scopes, each peer first gets a unit of up to two, anchor first: the session the peer last sent under (in this member's own order of opens, never a clock), else the oldest held that isn't the member's own pending or declared session; then the send session. C-3.1-1 to C-3.1-5 stay the rules for classical pairs. |
| **C-3.1-8** | Between peers in the DM session set, a member SHOULD bound its copies per relay (the contract's §11 copy count): each own frame id at most 4 distinct scopes and 8 pushes. A §6 re-seal run started by a heard loss or by the member's own confirmed declaration refunds the peer's pushes at most once per 6 h floor, and frees one place for its session's scope. A run inside that floor (revisions 196 to 198 and 201) refunds nothing and names its session as owed; while the floor runs, the member SHOULD record every re-seal to the peer sealed under the owed session, with its signature, as it seals it, whatever path sealed it, at most 100 DMs per peer, each with its newest 4 signatures (once 100 are recorded a new DM is refused and none is evicted, so a DM past the cap doesn't qualify; a DM already recorded still takes new signatures; revision 208), and only those counts then take the owed session's scope as a freed place, kept for a recorded copy until the floor ends; a recorded copy, held or carried by custody, never an original, MAY take one push past the 8 there, while the floor runs, spending no extra place. The push past the cap keys on the debt's granted scope, whether a granted bonus or an ordinary place already counted (revision 203), and is once per count per owed session (revision 204): floored runs grant a count at most 4 times per floor, one grant per owed session, each a place and one push past the 8, so within a floor it holds at most 8 places and 12 pushes (revision 205); each floored run whose debt names a session counts one of the 4, whether its scope was new to the count or already an ordinary place, and past 4 a floored run grants neither a place nor a push, so its DM waits for the floor's end; a push that would count past 8 + 4 is refused, a hard bound whatever else holds (a re-push that counts nothing is unaffected); a refund clears the grants (revision 208). A floored run past those grants leaves its refund cause pending, so the floor's end refunds it; only a recorded copy spends the push past the 8; a refund's grant leaves alone a bonus a floor grant set in the same floor, and skips only such a count: a recorded count no floor grant has reached yet takes the refund's place as usual (revision 208); and the kept place holds back only a floor grant's bonus, never a refund's place (revision 206). At each 60 s pass, for a peer with a refund cause still pending and no refund floor running (no refund stamped, or the last one's floor ended; revision 208), while a relay is carried and the table holds the peer, the pass SHOULD take the cause as a refund itself, with no run and no re-seal, so the held and custody copies push at the next round; a run's judge may take it instead, but it is taken once: one judge at a time holds the peer's cause (a claim kept in memory: a run waits for it, the pass skips it when held), reads it at its judge with no snapshot from a run's start, and clears it only once the outcome is final and only if unchanged, so a kill before that leaves it pending and the refund floor makes the retaken refund a no-op; a cause past 48 h lapses, and an unreadable one is cleared, never armed; a peer outside the keep set has its cause cleared with no refund, and a blocked peer receives nothing held; so the refund lands within one pass of the floor's end (revision 207). The place lasts as long as the count. |

> **Why the ids appear in the context.** Defence in depth only. The ikm is already pair-secret, so a
> spool holding both public node ids still cannot compute the scopeId.
>
> **Why our own unanswered reset is the exception (C-3.1-4, C-3.1-5).** The peer of a reset learns the new
> root only by receiving it, and until then it seals into the old root's scope and subscribes nothing else.
> Dropping both scopes for the wait — the rule before — left a pair the relay was the only path between with
> no scope at all: the reset stayed on the radios, and the peer's own new DMs, still under the old session,
> were no longer pulled. Keeping the old scope keeps that drain; letting the reset into it is how the peer
> hears of the new root; deriving the new root's scope is where the peer's answer lands. The confirmed-only
> bound stays for everything else, and the exception cannot be started by anyone but this member: it needs a
> root this member held and replaced. The refill is the reset alone, not every frame of the unanswered session
> (all of which carry its init): only the flagged frame is adopted under the receiver's one-minute reset floor
> and is exempt from its race-remnant guard (`docs/FORWARD_SECRECY_RATCHET.md` §7), and once the peer adopts it
> derives the new scope, where everything else was sealed. The reset is an ordinary sealed v2 DM, so a spool
> sees nothing new and §4.4's rule admits it unchanged.
>
> **Why a restore carries anchors (C-3.1-6).** A restored member holds no session: a backup that carried
> ratchet chains would re-seal indices its peers have already consumed. So its restore resets replace no root,
> and C-3.1-4 alone left them on the radios, which a pair the relay is the only path between does not share. The
> peer, meanwhile, still reads the old scope. The anchor is that scope's id and outer seal: enough to put the one
> reset where the peer reads and to drain the peer's frames there, among them the profile whose prekey a reset to
> a peer that rotated since the backup needs. It opens nothing inner-sealed. It is valid until the pair's next
> reset, so to the holder of the backup and its key it gives that era's envelopes, signal-lane cues and casts and
> a way to recognise the peer's subscriptions, the reach a carried group root already gives over a group scope
> (§10.3). A stale anchor, from a session that moved after the backup, reaches the peer only while the peer still
> drains that era as retiring, and otherwise costs one small push per re-send until the window closes.
>
> **On losing session state.** A device that loses its own session state cannot recover its scopes, save a
> restore's anchors (C-3.1-6). Otherwise continuity dies with the session and re-establishment takes an
> out-of-band re-meet, over the mesh or by QR. That is coherent with a continuity layer for existing contacts,
> and it is a privacy property: scope ids are unlinkable across session eras, except that a reset links the era
> it leaves to the one it opens for the spool that carries it (C-3.1-4, C-3.1-6).

### 3.2 The shared group root

The group sender-key scheme has no shared secret; `docs/GROUP_FORWARD_SECRECY.md` §8 defers exactly
this
object to here. The **group root** supplies it:

```
GroupRoot { root: 32 random bytes, version: Int (from 1), minter: nodeId }
```

Ordering, used throughout this section: `(version, minter)` compares `version` numerically, then
`minter` lexicographically.

#### Minting

| ID          | Requirement                                                                                                                                                             |
|-------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **C-3.2-1** | Any current member MAY mint `version = 1`, and only when it holds no root, has the Internet plane enabled for the group, and the group is fully ratchet-capable (§3.3). |
| **C-3.2-2** | The **preferred minter** is the creator if still a member, otherwise the smallest remaining node id. The preferred minter mints immediately.                            |
| **C-3.2-3** | Any other eligible member MUST wait `mintGrace` (§12) from when it first became eligible.                                                                               |
| **C-3.2-4** | The wait MUST be persistent state, not a process timer. A device that restarts hourly must not restart the clock.                                                       |

Competing v1 mints resolve by `(version, minter)`. The losing lineage's blobs are orphaned at spools
and
age out on `ttlMs`; members refill the winning scope through the ordinary §9.1 push half.

> **Why not creator-only.** The draft rule was creator-only, and its accepted gap was that a group
> whose
> creator never opts in gets no scope at all. The grace closes that gap while still damping
> concurrent
> mints, and it is the same mechanism that unfreezes a departure re-mint whose re-minter never comes
> back.

#### Distribution

Distribution is gossip on the existing seed channel. The root rides as additive fields of the
group-key
control payload (`GroupKeyPayload.gr`, `CTL_GROUP_KEY`, pairwise-sealed ctl DMs).

| ID          | Requirement                                                                                                                       |
|-------------|-----------------------------------------------------------------------------------------------------------------------------------|
| **C-3.2-5** | Every seed send and key-request response from a member that holds a root MUST carry the newest root that member holds.            |
| **C-3.2-6** | A member receiving a distribution that carries a root older than its own, or none while it holds one, SHOULD answer with its own. |
| **C-3.2-7** | A member SHOULD NOT echo a root straight back to the member it just learned it from.                                              |
| **C-3.2-16** | Every seed send and key-request response MUST carry the group's founding roster (`GroupKeyPayload.group`: id, members, departed, creator, name). A member holding no row for the group pins it from the seed, under the same derivation check as a group frame, before applying C-3.2-8..13. |

> **Why C-3.2-6.** The root has no acknowledgment, so a stale gossip is the only evidence that an
> earlier
> distribution to that member was lost. Without the correction, a sender that believes it already
> delivered will never retry. The answer is self-terminating: once the lagging member adopts, its
> next
> distribution carries the same `(version, minter)` and the branch stops.
>
> **Why gossip at all.** The seed outbox, key-request and re-send machinery is already the delivery
> system, so root healing costs no new mechanism, and a wiped minter passively recovers the current
> root
> from the first seed DM it receives.
>
> **Why the roster rides too (C-3.2-16).** C-3.2-9 and C-3.2-10 vet the sender and the minter against the
> founding roster, so a member that holds no row cannot adopt the root. Its DM scope carries the seed; the
> roster rides only the group's own frames, which only the group scope admits (§4.4); and that scope derives
> from the very root it could not adopt. A group founded while a member was reachable only over the relay
> therefore never reached them until they met by radio. The founding roster is pinned at founding anyway,
> so carrying it on the seed trusts nothing new: the receiver verifies that the id is the hash of the
> founding set exactly as it does for a group frame.

#### Adoption

| ID           | Requirement                                                                                                 |
|--------------|-------------------------------------------------------------------------------------------------------------|
| **C-3.2-8**  | A member MUST adopt a carried root only when its `(version, minter)` is strictly greater than the held one. |
| **C-3.2-9**  | The carrying DM's sender MUST be in the pinned founding roster and not departed.                            |
| **C-3.2-10** | `minter` MUST itself be in the pinned founding roster.                                                      |
| **C-3.2-11** | `version` MUST satisfy `version ≤ held.version + maxRootVersionJump` and `version ≤ maxRootVersion` (§12).  |
| **C-3.2-12** | A root MUST NOT be v1-wrapped.                                                                              |
| **C-3.2-13** | Adoption MUST be idempotent, and MUST NOT be rate-limited.                                                  |

> **Why C-3.2-10.** Otherwise any member wins every tie forever by naming a lexicographically
> maximal
> minter id belonging to nobody.
>
> **Why C-3.2-11.** Otherwise one grief-mint at `2³¹ − 1` puts every future legitimate re-mint out
> of
> reach and freezes the scope permanently. A legitimate version never exceeds the founding roster
> size:
> one mint plus at most `size − 1` departures, and rosters never grow. §12's ceiling of 16 is double
> the
> model's maximum. The residual, stated honestly: a member willing to burn the version space before
> departing can still freeze rotation. That is the same insider tier as grief-rotation below, and it
> leaves the mesh path untouched.
>
> **Why C-3.2-13.** Refusing a strictly greater root strands the device on a dead lineage with no
> way
> back, since it would keep gossiping a root everyone else ignores. Outbound chatter is bounded on
> the
> *send* side instead, by the per-(group, member) seed-send floor, which is the safe place for the
> bound.
> Authenticity comes from the carrying v2 session plus the frame signature, and a root is never
> v1-wrapped for the same harvest argument the seed rule uses.

#### Re-mint on departure

| ID           | Requirement                                                                                                                                                   |
|--------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **C-3.2-14** | On processing a signed `groupleave`, a member MUST record that a re-mint is due, in the same transaction as the leave-rekey send-chain reset.                 |
| **C-3.2-15** | The re-mint follows C-3.2-2/3/4: the deterministic re-minter mints `(fresh 32 bytes, version + 1)` immediately, any other remaining member after `mintGrace`. |

> **Why split the record from the mint.** That split is what makes rotation crash-safe, and the
> grace is
> what keeps a re-minter who is offline, or who has the plane switched off, from freezing rotation
> for
> everyone else. The leave-rekey already fans seed ctl DMs to every remaining member, so the new
> root
> rides them for free.

#### Convergence

Divergent departure views, and now several members reaching the end of their mint grace at once, can
transiently mint competing same-version roots. `(version, minter)` resolves them deterministically
and
the next processed departure mints strictly higher, so lineages collapse. A malicious member can
grief-rotate, bounded by C-3.2-11. That is the insider spam tier, the same posture as "a member can
spam
its own scope" (§6.4).

### 3.3 Group scopes

```
ctx      = UTF8(groupId ‖ "|") ‖ u32be(rootVersion)
scopeId  = HKDF(ikm = groupRoot, info = "knit/scope/v1/group/id" ‖ ctx, L = 32)
sealOkm  = HKDF(ikm = groupRoot, info = "knit/scope/v1/seal"     ‖ ctx, L = 64)  → sealKey ‖ nonceKey
```

| ID          | Requirement                                                                                                           |
|-------------|-----------------------------------------------------------------------------------------------------------------------|
| **C-3.3-1** | There is no separate scope-epoch field. `rootVersion` **is** the epoch.                                               |
| **C-3.3-2** | A member MAY keep the rotated-away scope subscribed for the 48 h drain window, under C-3.1-3's drain-not-refill rule. |
| **C-3.3-3** | Blobs MUST NOT be migrated between scope generations.                                                                 |
| **C-3.3-4** | A group that is not fully ratchet-capable has no root channel and therefore MUST have no scope.                       |

> **Why rotate both together.** A departure re-mint rotates root and version as one, so scopeId and
> seal
> keys rotate as one. A removed member knows the old id and could otherwise keep watching ciphertext
> flow: undecryptable, but observable. To a spool, the rotated scope is an unrelated fresh id.
>
> **Why no migration.** The new scope refills from members' custody by anti-entropy, re-sealed under
> the
> new keys with new blob ids. A migrated blob would link the generations, which is precisely what
> the
> rotation exists to prevent.

### 3.4 Key summary

| Key                                    | Derived from            | Rotates when                        | Held by                                          |
|----------------------------------------|-------------------------|-------------------------------------|--------------------------------------------------|
| DM `scopeId`, `sealKey`, `nonceKey`    | pairwiseRoot            | session replacement (wipe/reset)    | the two members                                  |
| group `scopeId`, `sealKey`, `nonceKey` | groupRoot + rootVersion | departure re-mint                   | current members, plus departed until the re-mint |
| groupRoot                              | minted at random        | never in place; replaced by re-mint | same                                             |
| pair `scopeId`, `sealKey`, `nonceKey`  | pairSecret (§3.5)       | never (identity-bound); dropped     | the two members                                  |
| commons `scopeId`, `sealKey`, `nonceKey` | the invite secret (§7.4) | never in place; the operator mints a new invite | every invite holder; the spool holds the id only |

### 3.5 Pair scopes

A DM scope needs a confirmed session, a session needs the peer's prekey, and the prekey travels only on
a `profile` frame inside a scope the pair already shares — so two people who have only ever exchanged a
**contact card** (their identity bundle as a signed link, `docs/CONTACT_CARD.md`) have no scope to meet
at. The **pair scope** is that meeting point: a scope both can derive from the two identities alone.

```
pairSecret = X25519(IK_self, IK_peer)                    // the identity DH keys — the hpkePub half of each bundle
ctx        = UTF8(idLow ‖ "|" ‖ idHigh ‖ "|")             // the §3.1 context, verbatim
scopeId    = HKDF(ikm = pairSecret, info = "knit/scope/v1/pair/id" ‖ ctx, L = 32)
sealOkm    = HKDF(ikm = pairSecret, info = "knit/scope/v1/seal"    ‖ ctx, L = 64)  → sealKey ‖ nonceKey
```

| ID          | Requirement                                                                                                                                                                                  |
|-------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **C-3.5-1** | A member MUST subscribe a pair scope only while an intro with that peer is pending, or for a bounded grace (`pairGrace`, §12) after its own session with the peer confirms — then drop it.       |
| **C-3.5-2** | A pair scope carries exactly the §4.4 DM frame set, with the pending peer as the counterpart. It has no rule of its own.                                                                      |
| **C-3.5-3** | A pair scope exists to establish the session. Once the DM scope (§3.1) exists it supersedes the pair scope; a member MUST NOT rely on a pair scope for anything else.                        |
| **C-3.5-4** | A member SHOULD hold at most `maxPairScopes` (§12) pair scopes at once.                                                                                                                       |
| **C-3.5-5** | The pair secret is a static-static agreement; every derivation from it is labeled, under `knit/scope/v1/…` (B-2-8) or the LoRa plane's compact-DM family `knit/lora/v1/…` (ADR 2026-10.x9fa: a directional key, nonce key and pairTag, `info = label ‖ sender ‖ recipient`), and never mixes with the ratchet's `knit/dm/v2/…`. Since that ADR the identity DH key also authenticates traffic, not only scope names. |

> **Why the identity keys.** They are the one input both parties hold *before* a session: the card is
> self-certifying (the node id is the hash of the bundle it carries), so a pinned card is exactly the
> same key the peer's own `profile` frame would deliver. X3DH has no identity-identity term and HPKE
> pairs the identity key with an ephemeral, so the static-static agreement is fresh material, and the
> HKDF labels keep it disjoint from both.
>
> **Why the grace.** The responder's session confirms on the initiator's first frame; the initiator's
> only on the responder's answer. The answer must reach a peer that holds no DM scope yet, and the pair
> scope is the only scope it holds — so the pair scope stays pushed into until the answer had time to
> land (the spool's own retention, 48 h), then goes away.
>
> **What it costs, stated honestly.** §10.3's "identity file only → no scope key" narrows to
> *conversation* scopes: a stolen identity file plus the peer's public bundle yields this one scope's
> id and outer seal, exposing the routing metadata of bootstrap-era frames (profiles and the first sealed
> ctl frames) while the scope is subscribed — never content, which is inner-sealed, and never a DM or
> group scope. And unlike a DM scope the id is stable per pair across eras, so a spool could link two
> bootstraps of the same pair; the subscription window (pending + grace) is what bounds that. A spool, a
> node-id holder and a card holder still cannot compute it.
>
> **Why no new frame or ctl.** The intro is an ordinary sealed `CTL_PROFILE` DM (ADR 020): its X3DH init
> rides every copy until confirmed, every deployed build reads it, and the pair scope carries it under
> the DM rule unchanged. The whole feature is a derivation and a driver; no spool changes.

## 4. Sealing [Client]

### 4.1 The sealed plaintext

```
pt = sig(64) ‖ signed
```

`signed` is the canonical `RelayEnvelope` CBOR, byte-for-byte what the mesh floods (ADR 005). No
wrapper
is needed: the signature is always exactly 64 raw Ed25519 bytes and every custodial frame is signed.
After unsealing, the ordinary inbound verification applies unchanged (§4.4).

### 4.2 Key schedule: the outer seal is scope-static

| ID          | Requirement                                                                                |
|-------------|--------------------------------------------------------------------------------------------|
| **C-4.2-1** | One seal key per scopeId, derived in §3, rotating exactly when the scopeId rotates.        |
| **C-4.2-2** | A blob's leading byte is the seal-scheme version. For the frame seal it is `sealv = 0x01`. |

Key selection is therefore a bijection with the scope: a blob pulled from scope S opens under S's
one
key. No hints, no trial decryption.

> **Why this amends the design-phase intent.** The design phase said "sealing keys rotate with
> ratchet
> epochs". Recorded here so it is not relitigated: per-epoch outer keys fail twice.
>
> 1. **DM fresh-epoch bootstrap.** The epoch identifiers needed to select a key (`se`/`ek`/`pe` in
     the
     > ratchet header) live *inside* the sealed blob, and a fresh epoch's key depends on a new DH
     public key
     > also inside it. The receiver of a first-of-epoch blob could neither select nor enumerate the
     key.
     > Deadlock by construction.
> 2. **Group seed-lag visibility inversion.** A blob sealed under a sender's epoch export would be
     > unopenable by exactly the seed-lagging member: the member for whom the frame must stay
     *visible* so
     > it custodies, re-floods and counts the undecryptable-frame signal that drives seed
     key-requests.
     > Epoch-sealing would starve the group scheme's own recovery loop.
>
> The cost is stated in §10: the outer seal protects **routing metadata** with a scope-generation
> horizon,
> not an epoch horizon. **Content** confidentiality and forward secrecy belong entirely to the inner
> v2
> schemes and are untouched, since what is inside `signed` is already epoch-ratcheted ciphertext. An
> epoch-keyed outer seal stays reachable as `sealv = 2` (§11), and the ratchet `exportEpochSeal`
> surfaces
> are reserved for it.

### 4.3 The deterministic seal

Spools dedupe by blob id, and any member may independently push the same frame, so sealing MUST be a
pure
function of (scope, frame).

```
nonce   = HKDF(ikm = nonceKey, info = "knit/scope/v1/nonce" ‖ SHA-256(pt), L = 12)
aad     = "knit/scope/v1" ‖ scopeId
ct      = AES-256-GCM(key = sealKey, nonce, pt, aad)
blob    = 0x01 ‖ nonce(12) ‖ ct
blobId  = SHA-256(blob)
```

| ID          | Requirement                                                                                        |
|-------------|----------------------------------------------------------------------------------------------------|
| **C-4.3-1** | Sealing MUST be deterministic: identical `(scope, frame)` MUST produce identical blob bytes.       |
| **C-4.3-2** | The synthetic nonce MUST be keyed by `nonceKey`. An unkeyed `SHA-256(pt)` nonce is non-conforming. |
| **C-4.3-3** | The aad MUST be `"knit/scope/v1" ‖ scopeId`.                                                       |

> **Nonce-reuse analysis.**
>
> - The nonce is a keyed synthetic IV, SIV-style, built from HKDF and SHA-256. No new primitive is
    > introduced. Identical frame ⇒ identical `(key, nonce, pt)` ⇒ identical blob ⇒ identical
    blobId, so
    > cross-uploader dedup and digest convergence hold by construction and a re-push is
    byte-identical.
> - Two *distinct* plaintexts collide on `(key, nonce)` only through a SHA-256 collision, or the
    2⁻⁹⁶
    > birthday over a per-scope set bounded by `maxFrames`. Negligible. The only parties able to
    *attempt* to
    > manufacture one are seal-key holders, that is, scope members, who can already read every blob
    in the
    > scope. GCM's nonce-reuse failure mode grants them nothing they lack.
> - The keying is load-bearing against a **confirmation oracle**. An unkeyed nonce would let a spool
    that
    > holds candidate frame bytes (say a cleartext-payload `groupleave` observed on the mesh)
    recompute the
    > nonce and link a mesh identity to a scopeId. `HKDF(nonceKey, …)` closes it.
> - The aad binds the scope and the scheme label, so a blob replanted into another scope, or fed to
    a
    > future scheme, fails authentication before any content parses.

### 4.4 Unseal validation and the frame-set rule

| ID           | Requirement                                                                                                                                                                                                                                                                                    |
|--------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **C-4.4-1**  | On a pulled or evented blob a member MUST, in order: verify `blobId = SHA-256(blob)`; open the AEAD; split `sig`/`signed`; decode the `RelayEnvelope`; verify the Ed25519 frame signature against the **pinned** sender key exactly as mesh inbound does; then apply the frame-set rule below. |
| **C-4.4-2**  | A blob failing any step MUST be discarded and quarantined (§9.3).                                                                                                                                                                                                                              |
| **C-4.4-3**  | The same rule governs the push side: only frames matching it MAY be sealed into a scope, and into a retiring scope only what C-3.1-5 allows.                                                                                                                                                    |
| **C-4.4-4**  | A scope with neither a DM peer nor a group id carries nothing.                                                                                                                                                                                                                                 |
| **C-4.4-14** | After the decode and before the signature, the envelope's `id` MUST have the shape its `type` is minted with: `profile-<senderId>-<sentAt>` for a `profile`, 11 base64url characters for a `talk`, and a 16-byte base64url id that re-encodes to itself for any other type.                    |

**DM scope.** The envelope's group field MUST be unset, and then per type:

| ID          | Requirement                                                                                                                                                                                                   |
|-------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **C-4.4-5** | `type` is `chat`, `profile` or `pqkeys`; anything else is rejected.                                                                                                                                           |
| **C-4.4-6** | For `chat`: sender and recipient are exactly this scope's two members, in either direction. For `profile` and `pqkeys`, which address nobody, the **sender** is one of the two members — there is no recipient to match. |
| **C-4.4-7** | For `chat`: the payload is sealed on the DM ratchet, `EncEnvelope.v` one of its versions (2, 3 since ADR 059, and 4, the post-quantum init form since ADR 2026-11.d97g) with the DM ratchet header (`r`) present. A `profile` or `pqkeys` carries no `EncEnvelope` and is exempt. |

**Group scope.** The sender MUST be in the pinned **founding** roster, and then per type:

| Frame type          | Where the group id lives                                    | Extra condition                                         | ID           |
|---------------------|-------------------------------------------------------------|---------------------------------------------------------|--------------|
| `chat` (group form) | envelope roster field                                       | `EncEnvelope.v = 2` with the group header (`g`) present | **C-4.4-8**  |
| `groupupdate`       | envelope roster field                                       | —                                                       | **C-4.4-9**  |
| `groupleave`        | its **payload**; the envelope field is unset                | —                                                       | **C-4.4-10** |
| `profile`           | names no group; the founding-roster check is the whole rule | —                                                       | **C-4.4-13** |
| anything else       | —                                                           | rejected                                                | **C-4.4-11** |

> **Why the per-type id location matters.** A rule that only reads the envelope silently excludes
> departures, which is the one frame remaining members most need over the Internet: it is what
> drives the
> leave-rekey and the scope rotation.
>
> **Why the founding roster, not the effective one.** A leaver is already departed by the time its
> own
> `groupleave` is evaluated, and a departed member's pre-departure frames stay legitimately
> re-servable.
> Admitting them is safe because the departure re-mint rotates the scope id: a departed member
> cannot
> reach the new scope at all, whatever the frame rule says.
>
> **Why v1-wrapped group chat is excluded.** A group with a scope is fully ratchet-capable by
> construction (C-3.3-4), so a v1 frame inside one is a peer that has since regressed, not a case to
> carry.
>
> **Why `profile` is scope-carried.** It carries `ProfileContent.prekey`, and the prekey is the one
> thing
> a sealed `CTL_PROFILE` can never carry: sealing a session-starter under a session that must
> already
> exist is circular. Until this rule admitted it, a peer reachable only over the Internet could not
> learn
> a rotated prekey at all, so a DM session that broke could never be re-established — and the group
> sender-key seeds that ride as ctl DMs never arrived either, which made a co-member's group frames
> permanently unreadable. The earlier reasoning here held that a profile's job is first contact, "
> which a
> scope by definition never has"; that is true of the *first* contact and irrelevant to every later
> one,
> since prekeys rotate for the life of a contact.
>
> Admitting it grants a sender nothing a flood does not. The frame is authenticated against the
`pubKey`
> *inside its own payload* (a node id is that key bundle's hash), so it is self-certifying inside a
> scope
> exactly as it is on the mesh, and it discloses strictly less than the cleartext copy already
> floods to
> everyone in radio range. It addresses no recipient and no group, which is why the DM half matches
> it on
> sender alone and the group half rests entirely on the founding-roster check. Receipts and
> reactions
> still ride as sealed chat-shaped ctl frames, since a scope-eligible pair is ratchet-capable by
> construction.

| ID           | Requirement                                                                                                                               |
|--------------|-------------------------------------------------------------------------------------------------------------------------------------------|
| **C-4.4-12** | A frame that passes MUST re-enter delivery inside a fresh mesh envelope with a full hop budget, through the custody re-serve path (§9.4). A `pqkeys` frame is the one exception (C-4.4-18). |

Dedup, idempotent delivery and roster vetting are the existing inbound gates, unchanged.

**`pqkeys`, a member's post-quantum keys** (knit-next ADR 2026-11.d97g and knit-ios ADR 2026-12.w2fp, one amendment
shared by both clients). The frame rides a DM or pair scope from either member (C-4.4-5 to C-4.4-7), and no group scope
(C-4.4-11) or commons (C-7.4-6). It is not custodial: no custody store or mesh digest holds it, so a member keeps its own
in a scope by these rules instead.

| ID           | Requirement |
|--------------|-------------|
| **C-4.4-15** | A member whose post-quantum key agreement is on MUST keep its own current `pqkeys` live in each DM or pair scope, never a retiring one, whose other member's pinned `profile` advertises it (the capability bit `0x1000000`), and MUST NOT push one into any other scope: never to a member without the bit, whose build quarantines the frame (C-9.3-1). It pushes no other member's `pqkeys`. |
| **C-4.4-16** | What it pushes MUST be a **wrapper**, never the published frame: the published frame's `payload` byte for byte under its `type` and `senderId`, a new canonical id (C-4.4-14), `sentAt` the member's clock at the wrap, and a new Ed25519 frame signature. The `version` and both signatures inside the payload are the published frame's, so a wrap is not a publish. One wrapper serves every scope and is kept across a restart; the member's next publish replaces it. |
| **C-4.4-17** | At the start of each heal round, before it pushes anything, the member MUST re-wrap when its wrapper's `sentAt` is at or before `now − ttlMs/2`, where `ttlMs` is the scope's declared retention (the smallest, when one round heals several scopes), and MUST store the new wrapper before it pushes it. The wrapper counts as held in each scope C-4.4-15 names: it is folded into the local digest (§9.1) and pushed whenever a `list` lacks it. A pushed wrapper also enters the accounted set (§9.6), so once a re-wrap replaces it, it folds as accounted and is never pulled back. C-9.2-1 applies to it unchanged. |
| **C-4.4-18** | A `pqkeys` frame that passes this section MUST re-enter delivery for this member alone and MUST NOT be flooded on to the mesh: the exception to C-4.4-12 and C-9.4-1. |

> **Why a wrapper.** A member publishes `pqkeys` once a week, when its post-quantum prekey rotates, and a DM scope keeps
> a frame 48 h. For most of the week the published frame is past C-9.2-1's guard, and once a spool has aged a copy out
> its tombstone (S-6.2-4) refuses the same bytes, so the published frame cannot be the copy a scope keeps. A wrapper
> re-stamps the same keys without minting a version: a member that holds the frame ignores the wrapper as an equal
> version, and one that missed the flood pins it. Re-wrapping at half the retention keeps a live copy listed, at one
> 9 kB blob per scope a day.
>
> **Why one wrapper, kept.** A wrapper per scope, or one per process start, mints a new id each time, and every stale
> one counts toward its scope's `maxFrames` until it ages out.
>
> **Why held, and accounted as it goes in.** A member that folds its current wrapper into its local view agrees with a
> spool that lists it, and its ordinary heal loop pushes it to a spool that does not, as it refills a custodied frame.
> Accounting it at the push, as C-9.4-3 accounts a direct push, keeps a replaced wrapper folded for the rest of its
> retention: otherwise the author would pull its own old wrapper back, a 9 kB download per scope a day.
>
> **Why not on the radios.** The author floods its `pqkeys` when it publishes, and a peer that missed the flood asks for
> it. A copy pulled from a scope is for the member that pulled it: flooding every member's pulled copy would put a 9 kB
> frame on the radios once a day per scope.

**A member's own re-seal of a DM** (knit-next ADR 2026-10.dmgw as amended; the relay-reroot contract §3, #325, #392). A
re-seal keeps its DM's id and `sentAt` and carries new bytes (a reset's, a lost re-root race's). Custody keeps the first
bytes under an id, so a scope refilled from custody (C-9.4-2) carries only the original, and a peer that dropped the
original and meets the member only through a spool would never see the re-seal.

| ID           | Requirement |
|--------------|-------------|
| **C-4.4-19** | A member MUST count its own newest re-seal of a DM as held in the peer's DM scope derived from the root the re-seal was sealed under, while that scope is live (never a retiring one, a pair scope or another peer's), until the frame's `sentAt + ttlMs`: it is folded into the local digest (§9.1), pushed whenever a `list` lacks it, and enters the accounted set (§9.6) when pushed. A newer re-seal of the same id replaces it; it MUST be dropped once the session's root moves past the one it was sealed under, once the DM's stored message is acknowledged, and once that message no longer exists (the person deleted it); a member that cannot read its messages keeps the re-seal and pushes none of that peer's that round. Its blob is the re-seal's own (§4.3 seals the bytes, never the id), beside the original's, and a held re-seal whose bytes custody also holds is one blob, folded once. C-9.2-1 and the size bound apply to it unchanged. Between peers in the DM session set (knit-pair `session-set` §6, revisions 68 and 80) every re-seal carries the sealer's clock as its `sentAt`, with the original time sealed inside (`ot`), so its `sentAt + ttlMs` runs from the re-seal and a relay carries it past the original's window; elsewhere a re-seal keeps the DM's `sentAt`. |

> **Why held rather than custodied.** Every custody's first-bytes rule is shared law on the mesh, and changing it would
> need a forged replacement refused on every node. The spool plane has no such rule: a scope may hold both blobs under
> one id, and the receiver's router keeps whichever opens. Holding the re-seal beside the original, and accounting it
> as it goes in, puts it in the scope at the next connected round of every relay the scope lives at, and lets it leave
> the member's view without the member pulling its own re-seal back.
>
> **How the reference client holds them.** The re-seals of one pass are bounded by the DMs still unacknowledged, and
> the reference client holds at most 400 per peer (a DM scope's `maxFrames`) and 1024, or 8 MiB, in all, evicting a
> pushed one before one no relay has taken, oldest first. It holds none while no relay is configured (the plane off), nor
> one whose root exports no scope; one made while a relay is configured but none is connected is held and pushed later. The hold is in memory, beside a persisted mark per message id that lasts until
> every relay of the scope's placement has taken, or already lists, the newest re-seal, or the entry leaves the hold.
> The first start of a process re-seals each marked DM it does not hold, still unacknowledged and inside the TTL, once,
> under the root current then, and records that it did once the re-seal is held: a later start clears such a mark
> instead of re-sealing it, unless a later re-seal of the same DM replaced the start's. A
> process death between a re-seal and its push costs one extra re-seal per mark, never one per restart or per pause.

### 4.5 Attachments

A chat frame does not carry its image; it names one. The name is the *ciphertext* hash of the
attachment
and it rides the mesh in cleartext on the frame, so a carrier blind to the sealed content can still
custody the bytes. Two frame shapes name one (§9.5 lists them). The plane carries the bytes as a
second
object class beside frames.

The input is that attachment ciphertext `A`: already AEAD-encrypted end to end under a key of its own
that lives inside the sealed `MessageContent` — or, in a commons (§7.4), beside the hash in the post's
cleartext `ChatContent.attachmentKey`, inside the room's seal — and already content-addressed by
`aHash = SHA-256(A)`. The key belongs to the file, not the send: a client that passes a file along reuses the
`A` and key it arrived under, and a picture from the radio room forwarded into a DM or group travels as its own
plaintext with no key at all, as public as the room post it came from. Neither changes this layer: the chunk seal
below still blinds every `A` from the spool alike.
This layer does not re-protect content that is already opaque. It blinds the *routing* of it,
exactly as
§4.2's outer seal does for frames.

```
aid       = HKDF(ikm = nonceKey, info = "knit/scope/v1/aid" ‖ scopeId ‖ aHash, L = 32)
total     = ceil(|A| / aChunkBytes)                          // aChunkBytes = 49152 (§12)
chunk_i   = A[i·aChunkBytes … min((i+1)·aChunkBytes, |A|))
apt_i     = aHash(32) ‖ u32be(i) ‖ u32be(total) ‖ chunk_i
nonce_i   = HKDF(ikm = nonceKey, info = "knit/scope/v1/anonce" ‖ SHA-256(apt_i), L = 12)
aad       = "knit/scope/v1/attach" ‖ scopeId
ct_i      = AES-256-GCM(key = sealKey, nonce_i, apt_i, aad)
achunk_i  = 0x03 ‖ nonce_i(12) ‖ ct_i
cid_i     = SHA-256(achunk_i)
```

| ID          | Requirement                                                                                                                                                                  |
|-------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **C-4.5-1** | `aid` MUST be keyed by `nonceKey`. Using `aHash` itself as the id is non-conforming.                                                                                         |
| **C-4.5-2** | The attachment chunk seal version is `0x03`.                                                                                                                                 |
| **C-4.5-3** | `aChunkBytes` is structural, not tunable (§12).                                                                                                                              |
| **C-4.5-4** | The header `aHash ‖ index ‖ total` MUST be sealed inside each chunk.                                                                                                         |
| **C-4.5-5** | Chunk sealing MUST be deterministic, on C-4.3-1's terms.                                                                                                                     |
| **C-4.5-6** | Chunks are addressed by `(aid, index)`, never by `cid`.                                                                                                                      |
| **C-4.5-7** | A fetcher MUST verify, in order: the AEAD; the sealed header against what it requested; and finally that the reassembled bytes hash to `aHash`, the address the frame named. |
| **C-4.5-8** | A member MUST bound every allocation sized by a peer-supplied `total` (§12's chunk ceiling).                                                                                 |
| **C-4.5-9** | An attachment failing any of C-4.5-7 is handled as §9.3 handles a bad blob.                                                                                                  |

> **Why the id is keyed.** `aHash` is public on the mesh. An unkeyed attachment id would hand a
> spool with
> *any* source of candidate hashes (an operator who also runs a node in radio range, a harvested
> disk) a
> confirmation oracle linking a mesh frame to a scope id. This is §4.3's known-plaintext argument
> applied
> to the object that actually travels in the clear, and it is the one place where the attachment
> plane is
> more exposed than the frame plane if you get it wrong.
>
> **Why `0x03`.** Distinct from the frame seal's `0x01` and from the `0x02` reserved for the
> epoch-keyed
> frame seal (§11), so the two openers can never be fed each other's blobs. The aad prefixes differ
> too
> and cannot alias: the scope id that follows is fixed-width, so a frame aad is always 45 bytes and
> a
> chunk aad 52.
>
> **Why fixed-size chunking.** A constant `aChunkBytes` is what makes a chunk's position a function
> of the
> attachment alone. There is no manifest object, and therefore nothing for two members to disagree
> about.
> A sealed chunk is `1 + 12 + 40 + 49152 + 16 = 49221` bytes, comfortably inside the 64 KiB
`maxBlob`.
>
> **Why the header is inside the seal.** It binds each chunk to its attachment and its position, so
> a
> chunk cannot be replayed elsewhere even by a scope member.
>
> **Why C-4.5-6.** A fetcher cannot know a chunk's content address before fetching it. `cid` exists
> so a
> spool can verify what it is asked to store, the way `blobId` does for a frame.

## 5. Scope configuration [Client]

A scope's operating parameters ride *inside the conversation itself*, end-to-end sealed like any
message.
A spool never sees spool lists or bounds provenance, and the config propagates over mesh and spools
alike
with no side channel.

```
CTL_SCOPE_CONFIG = 7      MessageContent.sc: ScopeConfigPayload?
ScopeConfigPayload {
    groupId: String?      // null ⇒ the DM pair of this ctl's endpoints
    spools:  [String]     // WSS URLs (may embed ?k= bearer tokens, §7.1)
    maxFrames: Int        // retention bounds the members assume and declare at SUB (§6.2)
    ttlMs:   Long
    maxBlob: Int
    version: Int          // minutes since 2026-01-01T00:00Z at the latest; monotonic per conversation
}
```

| ID        | Requirement                                                                                                          |
|-----------|----------------------------------------------------------------------------------------------------------------------|
| **C-5-1** | Carriage is a `MessageContent.ctl` value, not a new wire frame type.                                                 |
| **C-5-2** | The issuer is the ctl frame's authenticated sender, never a payload field.                                           |
| **C-5-3** | Any member MAY issue; in a DM, either party.                                                                         |
| **C-5-4** | Conflict resolution is last-writer-wins: highest `version`, ties broken by highest issuer node id lexicographically. `version` is a clock: an issuer writes the later of one past the eligible winner it holds and the whole minutes since 2026-01-01T00:00Z at issue. A receiver never refuses a config for its version: it holds every version and reads a held config only once its version is at most 10 past the receiver's own current minute, keeping each issuer's newest readable config beside any it cannot read yet. |
| **C-5-5** | Convergence-relevant bounds MUST come from the config, not from app constants.                                       |
| **C-5-6** | v1 defines no config acknowledgment and no capability bit.                                                           |

> **Status.** `ctl = 7` is **on the wire** (Appendix A): the reference client decodes it in both forms,
> stores each issuer's configs per conversation and reads the conversation's config as the highest
> `(version, issuer)` among those its clock has reached, keeping only `wss://` URLs (at most 8), clamping the bounds
> to §12's defaults, holding a version ahead of its own clock until the clock reaches it (C-5-4), and taking a group's only
> from a current member, sealed after that member's last leave. It issues configs to say where its conversations live
> and places each DM, pair and group scope by them (§5.1); it reads only the relays from a config, and still declares
> §12's default bounds at SUB.
>
> **Why a ctl and not a frame type.** ADR 016/018's lesson: `isCustodial` is a fixed list on
> deployed
> builds, so a new frame type floods but is never custodied, and the config is precisely the frame
> that
> must survive store-and-forward to reach offline members. As a ctl inside a sealed v2 chat frame it
> is
> custodied by every build, and an old build consumes it as the pinned chain-advancing silent no-op.
> Mesh-side wire stubs land additively, per `docs/WIRE_COMPAT.md`.
>
> **Why bounds live in the config.** ADR 006's lesson: convergence-relevant bounds baked into app
> versions
> diverge silently across upgrades. Pinned in signed per-scope state, every member and, via SUB,
> every
> spool reads the same numbers from the same place.
>
> **Why no ack.** The plane is purely additive continuity. The mesh path works regardless, and the
> LWW
> rule makes redundant delivery harmless, so delivery cadence stays client policy.

### 5.1 Homes and the public directory (client policy, non-normative)

The reference client spreads its users over Knit's public relays by giving each phone one **home** (ADR 2026-10.8kfx,
knit-spool-coordinator ADR 2026-10.txjf). Nothing on a spool depends on it; a client that ignores it still syncs.

**The directory.** `GET https://hosted.getknit.app/api/v1/public-spools` answers
`{"v":1,"spools":[{"host":"public-1.spool.getknit.app","state":"open","weight":1}]}`. A host is lowercase and must
match `^public-[1-9][0-9]*\.spool\.getknit\.app$`, else its entry is dropped; the relay is always
`wss://<host>/spool/v1`. `weight` is an integer from 1 to 64, and an entry outside that range is skipped as if it were
not open, never clamped. `state` is `open` or `draining`, and only `open` is picked. An unknown `v` keeps the copy the
client holds. The client reads it at most once a day while its Internet plane is on, and ships a copy (`public-1`,
open, weight 1) for a phone that has never read one.

**The pick.** For each open host and each `i` in `0 .. weight-1`:

```text
d = SHA-256( utf8("knit/home/v1" ‖ nodeId ‖ "|" ‖ host ‖ "|" ‖ decimal(i)) )
```

The host owning the largest `d`, compared as 32 unsigned bytes, is the home; on equal digests the smaller host wins,
which no real input reaches. `nodeId` is the canonical id string a contact card's `id` carries. Each slot is equally
likely to be the largest, so a host is picked with probability `weight / Σweight`, and integers alone decide it.

**Keeping it.** The home is picked once and stored, and a backup carries it. An install that predates homes keeps
`public-1`. A phone picks again only when its home is absent from the directory or exactly `draining`; an unknown state
keeps it, and with no open host a phone keeps its home (a fresh one takes `public-1`).

**Vectors.**

| nodeId | host | i | `d` |
|---|---|---|---|
| `aaaaaaaaaaaaaaaaaaaaaaaaaa` | `public-1.spool.getknit.app` | 0 | `3112683c9f974d5f07e42d628dd25d69c67f71016b14f8319e4a344ca730259e` |
| `abcdefghijklmnopqrstuvwxyz` | `public-2.spool.getknit.app` | 2 | `579c0df9b68b4cb0c7b39ecf35c72db998e9a66eeb06cd2512fa1d60c2d96c51` |

With directory A = `public-1` open w1, `public-2` open w3, `public-3` draining w5, and B = the same with `public-3`
open:

| nodeId | home under A | home under B |
|---|---|---|
| `aaaaaaaaaaaaaaaaaaaaaaaaaa` | `public-2` | `public-3` |
| `bbbbbbbbbbbbbhhhhhhhhhhhhh` | `public-2` | `public-2` |
| `mmmmmmmmmmmmmuuuuuuuuuuuuu` | `public-1` | `public-1` |
| `uuuuuuuuuuuuummmmmmmmmmmmm` | `public-1` | `public-3` |

Every node picks `public-1` against the shipped copy. `PublicSpoolsTest` pins these; change both together.

**Where a conversation lives.** A scope is synced at its own relays, not at every relay the phone holds:

- **A DM or pair scope:** the relays its config names that the phone may dial, `public-1` while the conversation has
  no config or the peer has never sent the phone one, the phone's home, and the relays the person added.
- **A group scope:** the same, without the home (a group's relay belongs to the group), and with `public-1` kept while
  any other member has never sent a config.
- **What a config can make a phone dial:** a public relay the directory still lists, or a relay the person already
  added. Never one of the peer's choosing. A relay the person parked is never dialled.
- **A phone whose person parked or removed `public-1`** uses no public relay and dials only its own.

A phone connects to its own relays, its home, and every relay one of its scopes names.

**What it issues.** A DM config names two relays, the issuer's home first, then the peer's home: the first relay of
the newest config the peer issued, else `public-1`. A phone issues one when its home is not named in the conversation's
config, and when the config still names a relay that is gone or `draining` and is neither home. A phone homed on
`public-1` issues nothing for a DM that has no config.

A group config names one relay. The creator issues it at creation when its home is not `public-1`. When that relay
drains or leaves the directory, any member issues its own home after a random wait of up to three minutes, unless a
newer config lands first. The issuer of the standing config issues it again when a member rejoins.

A phone also issues again, at the next version, a config of its own after its DM session root changes, and one it
wrote but may never have sent.

## 6. The spool [Spool]

### 6.1 Data model

Per scope, a spool holds nothing but:

- `blobId → (blob, arrivedAt)`, the live set;
- a **tombstone set** of evicted and expired blob ids, bounded, expiring on the same `ttlMs` clock;
- the rolling **digest** over the live blob-id set (§6.3);
- subscriber connections.

| ID          | Requirement                                                                                 |
|-------------|---------------------------------------------------------------------------------------------|
| **S-6.1-1** | A spool MUST NOT keep accounts, user rows, or any cross-scope index beyond the scope table. |

A spool that loses its disk is refilled by any member through §9. Spools are cattle.

### 6.2 Bounds, eviction, tombstones

A sealed frame hides its send time, so a spool orders by what it can see.

| ID          | Requirement                                                                                                                                      |
|-------------|--------------------------------------------------------------------------------------------------------------------------------------------------|
| **S-6.2-1** | A spool MUST evict oldest-by-`arrivedAt` when a scope exceeds `maxFrames`, and MUST expire a blob at `arrivedAt + ttlMs`.                        |
| **S-6.2-2** | Applied per-scope bounds are the most recent SUB's declaration, **clamped** to the spool's HELLO-advertised hard caps.                           |
| **S-6.2-3** | DIGEST MUST echo the applied bounds plus a `full` flag.                                                                                          |
| **S-6.2-4** | Evicted and expired ids MUST enter the tombstone set; a PUSH matching a tombstone MUST be refused `tombstoned` and MUST NOT re-enter the digest. |
| **S-6.2-5** | LIST responses MUST carry the tombstone ids.                                                                                                     |
| **S-6.2-6** | On PUSH a spool MUST verify `blobId = SHA-256(data)` (refuse `bad_id`) and MUST enforce `maxBlob`.                                               |
| **S-6.2-7** | Tombstone sets MUST be count-bounded as well as TTL'd, dropping oldest first (§12).                                                              |

Different spools may therefore hold different sets. That is fine: spools never sync with each other
and
clients union them.

> **The re-push churn loop**, a client re-uploading what a spool just evicted, is closed by three
> guards
> together: S-6.2-4 refuses it, S-6.2-5 tells the client before it wastes an upload, and C-9.2-1
> stops the
> client emitting it at all.
>
> **Why S-6.2-6.** A third party must not be able to poison an honest spool's digest.
>
> **Why S-6.2-7.** Without a count bound, a member cycling unique blobs through eviction grows the
> set at
> push rate for a whole `ttlMs`. Dropping a tombstone early merely re-admits a blob that then ages
> out
> through the ordinary TTL: bounded churn, never divergence.
>
> **Delivery facts do not exist at this layer.** Receipts are just more sealed frames inside a
> scope, and
> spool copies of everything age out on the TTL uniformly.

**Forgotten scopes.** A spool may forget a scope entirely, through watermark shedding (§6.4), an
operator wipe, or a restart of a non-persistent spool, while connections still hold subscriptions
for it.

| ID           | Requirement                                                                                                                                                              |
|--------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **S-6.2-8**  | The subscription survives on the connection. `list`/`pull` against a forgotten scope MUST answer empty (an empty `list` response, all ids `missing`) and MUST NOT error. |
| **S-6.2-9**  | The next `push` **recreates** the scope, applying §6.4's creation gates exactly as for an unknown scope id.                                                              |
| **S-6.2-10** | On recreation the bounds re-apply from the connection's most recent declaration, and the spool MUST send the recreated scope's fresh `digest` before the push's `ok`.    |

### 6.3 The digest

```
digest(S) = XOR over b ∈ S of FNV1a64(b)      // b = the raw 32-byte blobId
FNV1a64: h = 0xcbf29ce484222325; per byte: h = (h XOR byte) × 0x00000100000001b3 (mod 2⁶⁴)
digest(∅) = 0
```

Order-independent and self-inverse, so add and remove are O(1). Wire form is 8 bytes big-endian as a
byte
string (B-2-7). This is the mesh's custody digest with raw-byte input instead of UTF-8 frame-id
strings.

### 6.4 Abuse posture

| ID          | Requirement                                                                                                                                                                                                                                                        |
|-------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **S-6.4-1** | Per-scope quotas (§6.2) apply, so a spamming member thrashes only its own conversation.                                                                                                                                                                            |
| **S-6.4-2** | The first SUB or PUSH for an unknown scope id MAY demand a PoW stamp (§8), at the difficulty advertised in HELLO.                                                                                                                                                  |
| **S-6.4-3** | A spool SHOULD cache accepted `(scopeId, day)` pairs so honest clients pay roughly once per scope.                                                                                                                                                                 |
| **S-6.4-4** | Per-IP and per-connection rate limits are signalled with `rate` + `retryMs`.                                                                                                                                                                                       |
| **S-6.4-5** | A global storage watermark with oldest-scope shedding is operator policy. When a spool sheds, the recommended shape is a **whole-scope drop, tombstones included**, followed by an empty `digest` (count 0, digest 0) to that scope's still-connected subscribers. |
| **S-6.4-6** | A spool MAY cap the live connections subscribed to one scope. A `sub` entry that would take a scope past the cap is refused `quota`, with the record's `q` and that entry's `scope`; the batch's other entries are answered as usual. The cap MUST NOT apply to a commons room (§7.4), nor to a connection that already holds a `sub` for the scope. Its size is operator policy, and one below a full group's devices refuses real members. |

> **Why a subscriber cap.** Every record a scope carries leaves once per other subscriber, and anyone who learns a
> scope id may subscribe (§10.4). Without a cap, one party multiplies a scope's egress by as many connections as it
> opens, for pushes, casts (§7.7) and sigs (§7.8) alike, and every per-connection budget counts what comes in, not the
> copies that go out. A cap bounds that multiplier for every lane at once. The answer is `quota` because a client
> already parks a scope refused it (C-9.1-5), so a cap needs no new error code, record or HELLO key, and a client
> that predates it behaves correctly. A commons room is exempt because it is meant to hold many members, and its own
> budgets (§7.4) already bound its pushes.

> **Why shedding drops tombstones too.** A shed scope is exactly the "wiped spool" §9.1 refills, and
> surviving tombstones would refuse the very re-pushes that refill it. The empty digest makes
> subscribers
> refill immediately instead of on the next reconnect.
>
> **Private spools.** A bearer token in the WSS URL (§7.1) is zero-config access control for
> self-hosters,
> and the URL lives only inside the sealed scope config anyway.

### 6.5 Attachments at the spool

A spool that supports attachments (it says so in HELLO, §7.3) keeps, per scope, a second table
alongside
§6.1's: per `aid`, the declared `total`, the bytes held, an `arrivedAt`, and the stored chunks keyed
by
index. Chunks are opaque, exactly like frame blobs.

| ID          | Requirement                                                                                                                                           |
|-------------|-------------------------------------------------------------------------------------------------------------------------------------------------------|
| **S-6.5-1** | The attachment quota is per-scope **bytes** (`maxAttachBytes`), taken from the spool's own HELLO. It MUST NOT be part of the SUB-declared bounds.     |
| **S-6.5-2** | Over budget, a spool MUST evict the oldest whole `aid` by `arrivedAt`, never individual chunks.                                                       |
| **S-6.5-3** | An attachment that cannot fit the budget even alone MUST be refused `quota`.                                                                          |
| **S-6.5-4** | TTL is stamped at the first chunk and MUST NOT be extended by later chunks.                                                                           |
| **S-6.5-5** | Tombstones apply in §6.2's shape, with the same TTL and count bound: `aput` against a dead `aid` is refused `tombstoned`, and `ahave` answers `dead`. |
| **S-6.5-6** | On `aput` a spool MUST verify `cid = SHA-256(data)` (refuse `bad_id`) and MUST enforce `maxAChunk` and the byte quota.                                |
| **S-6.5-7** | First write wins at a position: an identical `cid` is acked idempotently, a differing one is refused `conflict`.                                      |
| **S-6.5-8** | A whole-scope shed drops that scope's attachments and their tombstones with it.                                                                       |
| **S-6.5-9** | Attachments MUST NOT be folded into the scope digest.                                                                                                 |

> **Why the quota is the spool's alone.** Members must agree on frame bounds because the frame
> digest
> folds over them. Attachments are outside the digest, so a per-scope declaration would buy no
> convergence
> and only add a field two members could disagree about.
>
> **Why whole-`aid` eviction.** Half an attachment is useless to every member and would show up in
> the
> bitmap as progress that can never complete.
>
> **Why S-6.5-4.** Otherwise a member trickling one chunk an hour pins an attachment indefinitely.
>
> **Why S-6.5-7.** Honest members never differ, because §4.5's seal is deterministic. The refusal
> exists
> so one member cannot poison an attachment for the rest of the scope.
>
> **Why S-6.5-9 is the load-bearing decision of this section.** It is the mesh's own lesson
> restated:
> anything a digest folds over must be bounded by a rule identical on every node, or the two sides
> never
> converge and re-attempt forever. A byte quota is precisely the kind of operator- and
> device-tunable knob
> that cannot be identical, which is why the mesh keeps `ForwardEntity.attachmentHash` out of
> `StoreDigest` and bounds carrier blobs with a purely local budget. Attachment presence is
> therefore
> discovered by **asking** (`ahave`), not by anti-entropy, and a spool holding fewer attachments
> than a
> member is not divergence. It is the quota working.

## 7. The record layer [Both]

### 7.1 Binding and connection lifecycle

| ID          | Requirement                                                                                                                                                                                                                                   |
|-------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **B-7.1-1** | Transport is WSS (TLS WebSocket). URL shape: `wss://host[:port]/spool/v1[?k=<token>]`.                                                                                                                                                        |
| **C-7.1-2** | A client MUST refuse a non-TLS spool URL. Development builds MAY allow `ws://`; release builds MUST NOT, at entry and again at dial time.                                                                                                     |
| **S-7.1-3** | A private spool MUST compare `k` in constant time and close `4001` before HELLO on mismatch.                                                                                                                                                  |
| **B-7.1-4** | Exactly one CBOR record per WebSocket binary message. WS provides the framing.                                                                                                                                                                |
| **B-7.1-5** | Each direction sends `hello` first. The spool advertises `v` (highest supported record-layer version), `min`, `limits` and `powBits`; the client answers with the chosen `v` in `[min, v]`, and nothing else identifying in either direction. |
| **B-7.1-6** | No version overlap closes `4002`.                                                                                                                                                                                                             |
| **B-7.1-7** | A `hello` *after* negotiation is malformed in-band traffic: answer `err malformed` and keep the connection. Close `4000` covers pre-hello traffic only.                                                                                       |
| **B-7.1-8** | The client stamps `q`, monotonically increasing per connection; terminal responses (`ok`/`err`) echo it. Server-initiated records (`digest`, `event`, `blob`, `achunk`, a relayed `cast` or `sig`) carry no `q`. Two client records carry no `q` and are never answered: a `cast` (§7.7, S-7.7-2) and a `sig` (§7.8, S-7.8-2).                                                         |
| **B-7.1-9** | All scope operations require a prior `sub` for that scope on the same connection, `not_subscribed` otherwise.                                                                                                                                 |
| **S-7.1-10** | A spool at its connection cap MAY refuse the upgrade at the transport layer with `503`, and SHOULD send `Retry-After`. It MUST NOT use a close code to say so.                                                                              |
| **C-7.1-11** | A client MUST treat a refused upgrade as a transient transport failure and keep its own reconnect backoff. It SHOULD apply a `Retry-After` as a *floor* on the next wait, and MUST keep its jitter on top.                                  |

WS close codes: `4000` malformed pre-hello traffic · `4001` auth · `4002` version · `4003` abuse. A spool
going away closes with the standard `1001`, and so does one closing the members of a room it stopped running
or changed (S-7.4-21). Neither is a refusal: a client reconnects under its own backoff.

*Rationale (S-7.1-10, C-7.1-11).* None of the four close codes means "come back later", and `4003`
would tell a client it misbehaved when it did not — being full is a property of the box, not of the
protocol, so it is reported in the layer that owns capacity. The floor-not-replacement rule is what keeps
a long refusal from getting cheaper over time, and the jitter is what stops a population of clients one
spool turned away in the same instant from returning in the same instant.

### 7.2 Frame records

Field names are the CBOR map keys. `bstr32`/`bstr8` are byte strings of that length.

| Record   | Direction   | Fields                                                                                                                       | Semantics                                                                                                                                                                                                                       |
|----------|-------------|------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `hello`  | both, first | `t, v: Int` (+ spool→client: `min: Int, limits, powBits: Int`)                                                               | Version negotiation. `limits = { maxBlob, maxRecord, maxScopes, maxPull, maxFramesCap: Int, maxTtlMs: Long }`, plus `maxAttachBytes, maxAChunk, maxAget: Int` on an attachment-capable spool (§7.3). `powBits = 0` disables PoW |
| `sub`    | c→s         | `t, q: Long, subs: [ { scope: bstr32, bounds: { maxFrames: Int, ttlMs: Long, maxBlob: Int }, pow?: { n: Long, d: Long } } ]` | Subscribe and declare bounds. An unknown scope with PoW on requires a valid stamp or answers `err pow`. Response: one `digest` (or scoped `err`) per scope                                                                      |
| `digest` | s→c         | `t, scope: bstr32, digest: bstr8, count: Int, full: Bool, bounds`                                                            | The anti-entropy cue, sent on sub and whenever the spool chooses. The client treats the latest as the anchor                                                                                                                    |
| `list`   | c→s / s→c   | `t, q, scope` / `t, q, scope, blobIds: [bstr32], tombstones: [bstr32]`                                                       | The id exchange behind a digest mismatch                                                                                                                                                                                        |
| `pull`   | c→s         | `t, q, scope, blobIds: [bstr32]` (≤ `maxPull`)                                                                               | Answered by `blob`* then `ok { q, missing?: [bstr32] }`                                                                                                                                                                         |
| `blob`   | s→c         | `t, scope, blobId: bstr32, data: bstr`                                                                                       | One pulled blob                                                                                                                                                                                                                 |
| `push`   | c→s         | `t, q, scope, blobId: bstr32, data: bstr, pow?`                                                                              | Store. The spool verifies hash, size, quota and tombstone, folds the digest, fans out `event`                                                                                                                                   |
| `event`  | s→c         | `t, scope, blobId: bstr32, data: bstr`                                                                                       | Live delivery to every *other* subscriber of the scope, uploader excluded. Best-effort: a spool may disconnect a slow consumer, and correctness rests on §9                                                                     |
| `ok`     | s→c         | `t, q: Long, missing?: [bstr32]`                                                                                             | Terminal ack                                                                                                                                                                                                                    |
| `err`    | s→c         | `t, code: String, q?: Long, scope?: bstr32, msg?: String, retryMs?: Long`                                                    | Terminal error, connection-scoped when `q` is absent                                                                                                                                                                            |

A spool's `hello` may also carry optional capability fields, each defined in its own section and each
signalled by its presence: `commons` and `rooms` (§7.4), `moderation` (§7.5), `turn`, `turnHosts`, `ent`, `entGates`
and `stun` (§7.6), `cast` (§7.7) and `sig` (§7.8).

**Error registry** (append-only; unknown codes are terminal-generic): `version`, `pow`,
`tombstoned`,
`quota`, `too_large`, `bad_id`, `rate`, `not_subscribed`, `malformed`, `internal`, `conflict`,
`ticket`.

| ID          | Requirement                                                                                                                                                                           |
|-------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **B-7.2-1** | `version` is reserved and MUST NOT be emitted in v1. A hello mismatch is close `4002`, not a record. The code exists so a future record-level versioning use never has to recycle it. |
| **B-7.2-2** | `conflict` is emitted only by `aput` (§7.3).                                                                                                                                          |
| **B-7.2-8** | `ticket` is emitted only on a spool that takes entitlement tickets (§7.6, experimental): to an `ent`, and to a `turnreq` or an `aput` on a connection whose HELLO `entGates` gates that verb, always with the record's `q`. `msg` carries one word; `size`, an attachment larger than the uploader's ticket allows, and `budget`, the uploader's day spent, are two of `aput`'s. It is never a strike, and never the answer to a `sub`. |
| **S-7.2-3** | A spool SHOULD send a fresh `digest` to a scope's subscribers whenever the live set changes beyond a single acked push: eviction pressure, TTL expiry, a watermark shed.              |
| **C-7.2-4** | A client MUST NOT *rely* on unsolicited `digest`. It is best-effort fan-out like `event`; §9.1 on reconnect is the correctness anchor.                                                |
| **S-7.2-5** | A `pull` beyond `maxPull` MUST be truncated to `maxPull`, never answered with an error. Ids beyond the cap appear in neither `blob`s nor `missing`.                                   |
| **C-7.2-6** | A client that overshoots `maxPull` re-pulls the remainder.                                                                                                                            |
| **S-7.2-7** | A duplicate `push` (blobId already live) MUST be acked `ok` with **no** `event` fan-out. The push row's fan-out applies to newly stored blobs only.                                   |

> **Why S-7.2-7 is safe.** Content addressing makes the duplicate byte-identical, so subscribers
> either
> already have it or will heal via digest.

### 7.3 Attachment records

| Record   | Direction | Fields                                                         | Semantics                                                                                                                                          |
|----------|-----------|----------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------|
| `ahave`  | c→s       | `t, q, scope: bstr32, aid: bstr32`                             | What does this spool hold for this attachment? Answered by `ahas`                                                                                  |
| `ahas`   | s→c       | `t, q, scope, aid, total: Int, bits: bstr, dead: Bool`         | `total = 0` ⇒ never seen; `dead` ⇒ tombstoned (§6.5); `bits` is the presence bitmap — chunk *i* is bit *i mod 8*, **MSB-first**, of byte *i div 8* |
| `aget`   | c→s       | `t, q, scope, aid, from: Int, n: Int` (≤ `maxAget`)            | Answered by `achunk`* then a bare `ok { q }`                                                                                                       |
| `achunk` | s→c       | `t, scope, aid, idx: Int, total: Int, cid: bstr32, data: bstr` | One sealed chunk. Carries no `q`, exactly like `blob`                                                                                              |
| `aput`   | c→s       | `t, q, scope, aid, idx, total, cid: bstr32, data: bstr, pow?`  | Store one sealed chunk. Refused `ticket` on a connection whose HELLO gates files (§7.6)                                                            |

| ID          | Requirement                                                                                                                                                 |
|-------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **S-7.3-1** | Indices the spool lacks simply do not arrive from `aget`. Nothing enumerates them back, and `ok.missing` stays a frame-only field.                          |
| **S-7.3-2** | An `aget` overshooting `maxAget` MUST be truncated, never answered with an error (S-7.2-5, reapplied).                                                      |
| **S-7.3-3** | `aput` follows §6.5: `cid` verified, `maxAChunk` and the byte quota enforced, tombstones refused, first write wins with `conflict` on a differing re-write. On a connection whose HELLO gates files, the uploader's own ticket is checked first and a refusal is `ticket` (S-7.6-22). |
| **S-7.3-4** | Attachments MUST NOT be fanned out with `event`.                                                                                                            |
| **S-7.3-5** | A spool advertises attachment support by including `maxAttachBytes`, `maxAChunk` and `maxAget` in HELLO's `limits`: all three, or none.                     |
| **C-7.3-6** | A client MUST NOT send `ahave`/`aget`/`aput` to a spool that omitted them.                                                                                  |

> **Why S-7.3-4.** A member learns an attachment exists from the frame that names it, not from the
> spool,
> so a push-time fan-out would deliver bytes nobody has a reference for yet.
>
> **Why capability negotiation is a gate, not a hint.** B-2-2 says unknown records are skipped, and
> a
> skipped request is never answered, so an optimistic `ahave` to a v1 spool leaves that `q`
> outstanding
> until the client's request timeout, once per attachment, per scope, per heal round. Support is
> additive
> and needs no record-layer version bump precisely because the flag carries it.

### 7.4 The commons

Optional **shared scopes on a spool**, called rooms: each one a room for everyone on a private relay who holds
its invite — a household, a team, one organisation — where the members hold the invite and the spool holds
only its hash. A spool runs any number of rooms, each from an invite of its own; until the 2026-10-24
revision it ran at most one (Appendix B), and since the 2026-10-25 revision it may change them without a
restart (S-7.4-21). The reference daemon implements the spool half (`knit-spool commons-invite`,
`SPOOL_COMMONS_*`); the derivations and the client half are normative here.

**The invite and its two halves.** The invite is `knit-commons:v1:<base64url, unpadded>` around a
32-byte `secret`.

```
scopeId = SHA-256(UTF8("knit/spool/v1/commons") ‖ secret)                       // the spool's half
tag     = SHA-256(UTF8("knit/spool/v1/commons-tag") ‖ scopeId)[0…8)             // the room's name in HELLO
sealOkm = HKDF(ikm = secret, info = "knit/spool/v1/commons-key", L = 64)         // the members' half
sealKey = sealOkm[0…32)        nonceKey = sealOkm[32…64)
```

The id is a bare hash under the transport-plane prefix rather than an HKDF under `knit/scope/v1/…`
(B-2-8) because the *spool's* side computes it — `knit-spool commons-invite` mints the secret and prints
the id an operator configures — and the daemon owns that derivation; the seal keys follow it into the
same family so the two halves read as one invite. A spool never learns `secret` and implements no key
derivation at all, which is what makes "the spool cannot read its own commons" structural rather than a
promise.

Both halves are per secret, so two invites are two independent rooms and nothing above changes when a
spool runs several. What a second room adds is a way for a member to find its own room in a HELLO that
lists them all without the spool publishing any id: the **tag**, a one-way hash of the id. The spool
computes it from the id it was configured with, a member from the id it derives, and since a `sub` takes
the id itself, a tag lets nobody subscribe.

| ID           | Requirement                                                                                                                                                                                                                                                                                                                                                                               |
|--------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **S-7.4-1**  | A spool advertises the rooms it runs in HELLO: `rooms: [ { tag: bstr8, name?, maxFrames, ttlMs, maxBlob, attach? } ]` lists every room, one entry each, and `commons: { name?, maxFrames, ttlMs, maxBlob, attach? }` repeats the first entry without its `tag` (`attach` omitted when false, in both). A spool running more than one room MUST send both fields. One running a single room SHOULD send both, and MAY send `commons` alone, the form that predates `rooms`. One running none sends neither. Neither field may carry a scope id in any form other than the one-way `tag` (B-7.4-16). Presence of the fields is the capability signal. (Amended 2026-10-24: it was `commons` alone, for one room per spool.) |
| **S-7.4-15** | `rooms` is never empty, `commons` carries exactly the `name`, bounds and `attach` of `rooms[0]`, and no two entries share a `tag`: a spool MUST NOT run two rooms whose tags are equal.                                                                                                                                                                                                  |
| **B-7.4-16** | A room's `tag` is `SHA-256(UTF8("knit/spool/v1/commons-tag") ‖ scopeId)[0…8)`, 8 bytes, encoded as a CBOR byte string (B-2-5). The spool computes it from the scope id it was configured with, a member from the scope id it derived from the invite.                                                                                                                                     |
| **S-7.4-2**  | Each room's bounds are the operator's, pinned. A `sub` for a room MUST apply that room's bounds, ignoring what the client declared, and echo the applied bounds in the `digest` (S-6.2-3 unchanged).                                                                                                                                                                                      |
| **S-7.4-3**  | Every room exists before any HELLO advertises it, so none is ever an unknown scope: the §6.4 creation gates (proof of work, the new-scope bucket) MUST NOT apply to a room, and a spool MUST NOT shed one under the storage watermark. (Amended 2026-10-25: every room existed from the spool's boot.) |
| **S-7.4-21** | A spool MAY change the rooms it runs while it runs: start running a room, stop running one, or change one's entry. A HELLO already sent is never revised (B-7.1-5), so a spool that stops running a room, or changes the bounds or `attach` it advertised for one, MUST close every connection subscribed to that room's scope with `1001`, and SHOULD close no other connection for that change. A room it starts running exists before any HELLO advertises it (S-7.4-3). A room it stops running is an ordinary scope from then on: no longer pinned, budgeted or exempt from the creation gates, it ages out under §6.2 like any other. A change to a room's `name` alone need not close anyone: the next HELLO carries it. |
| **S-7.4-4**  | Pushes into a room are bounded by a budget **per room** and by a **spool-wide** total over all its rooms, both in addition to the per-connection one. A refusal under either is `err rate` with `retryMs`, and MUST NOT count as a strike (§6.4) — congestion on a shared room is not evidence any one member misbehaved. A push refused under one budget MUST NOT be charged to the other. (Amended 2026-10-24: with one room, the spool-wide budget was the room's.) |
| **S-7.4-5**  | Attachment records (§7.3) naming a room are answered `err malformed` unless that room's entry advertised `attach = true`.                                                                                                                                                                                                                                                                   |
| **S-7.4-19** | A room's `name` is optional, entry by entry. A spool with no access token (S-7.1-3) SHOULD NOT advertise names: anyone who connects reads its HELLO.                                                                                                                                                                                                                                     |
| **B-7.4-20** | §7.5's `moderation` is spool-wide: it covers every room alike. There is no per-room form: a room entry carries no moderation field, and a client reads none there.                                                                                                                                                                                                                      |
| **C-7.4-6**  | The commons frame set: `type = profile` from any sender, and `type = commons` whose payload names *this* scope id and carries exactly one of a `chat` and a `reaction`, from a sender whose key is pinned. A `chat` carries no `enc`; an attachment it names carries its type (`attachmentMime`) and its own key (`attachmentKey`) beside the hash, so the blob is ciphertext as §4.5 requires and its address correlates with nothing outside the room. A `reaction` names its target post by a canonical frame id (C-4.4-14's shape) and an emoji or none. Both address nobody (`recipientId` and `group` unset). Nothing else — no receipts, no DM-form chat. A `chat` may also carry `s`, its body's formatting as one byte string (knit-next ADR 2026-10.p95v), which a client that does not read it skips. On the push side a member seals only its **own** frames, and pushes only its **own** attachments. |
| **C-7.4-13** | A reaction applies latest-`sentAt`-wins per (target post, reactor), a retraction (no emoji) included, so an unordered listing and a restart's re-pull converge. It applies only to a post of the same room or to one the member does not hold yet; a target held in another conversation is someone naming an id from elsewhere, and is dropped. A member's newer reaction to a post supersedes its older one in what it pushes; the older blob ages out on the room's TTL. |
| **C-7.4-14** | A commons attachment is fetched only through the commons scope (§9.5), never asked for over the mesh: a member reads its want from its own record of the posts it delivered, since none of them is custodied. A fetch the spool answers `total = 0` SHOULD be retried while the post is fresh — its author pushes the post and its chunks in one round — and then left to a slow recheck, because its author may never upload it. Attachment records go only to a spool whose HELLO said `attach` for that room (S-7.4-5). |
| **C-7.4-12** | A post's delivery receipt MUST NOT enter the commons scope. A member that wants to acknowledge one does so as it would a group message: a sealed receipt to the author, carried by the pair's own DM scope (§3.1) once a session exists.                                                                                                                                              |
| **C-7.4-7**  | A `profile` pulled from the commons re-enters delivery through §9.4 unchanged (it pins the member). A `commons` post MUST NOT: it is delivered to the room's thread through its own door and is never custodied, originated or relayed on the mesh. §9.4 does not apply to it.                                                                                                              |
| **C-7.4-8**  | A `commons` post whose sender is not yet pinned MUST be deferred, not quarantined (§9.3): the listing is unordered and the member's profile is on its way. The deferral MUST be bounded, after which the blob is quarantined.                                                                                                                                                              |
| **C-7.4-9**  | Every accepted blob in a commons is accounted (§9.6), a post because custody never holds it and a profile because the member's push set is its own frames only. The accounted bound MUST clear the room's pinned `maxFrames`.                                                                                                                                                               |
| **C-7.4-10** | A member keeps its own `profile` live in the commons: it is pushed with the member's posts, and when the spool tombstones it (count-evicted inside the member's republish window) the member MUST publish a fresh stamp rather than wait. An id the spool has tombstoned MUST be dropped from the member's local fold for that scope.                                                          |
| **C-7.4-11** | A room is subscribed at exactly the spool that runs it, and only once that spool's HELLO has advertised it: an entry in `rooms` carrying the room's `tag`, or, from a spool that sends no `rooms`, a `commons`. A member MUST NOT mine proof of work for it. (Amended 2026-10-24: any advertised commons sufficed.)                                                                    |
| **C-7.4-17** | A member reads its room from the entry whose `tag` it computes (B-7.4-16): the name, the bounds and `attach`. When HELLO carries `rooms` it MUST ignore `commons`. A tag absent from `rooms` means the spool does not run that room, and C-7.4-11 then forbids a `sub`; a tag on more than one entry MUST be read the same way for that connection. Without `rooms`, `commons` describes the one room the spool may run and does not say which; the answer to a `sub` tells (the note below). |
| **C-7.4-18** | A member MUST NOT leave a room, or drop its history, because it took an invite to another room at the same spool: two secrets at one spool are two rooms. Whether a room it holds was rotated away is told by that spool — its tag absent from `rooms` (C-7.4-17), or, at a spool without `rooms`, the answers the note below reads — and never by an invite.                          |

> **What it is not.** Not the Nearby room (§1.4): the room is keyed, private to its invite, and its authors are
> pinned peers — the closest shape in this document is a group whose roster is "whoever the operator gave the
> invite to". Not a group either: no roster is pinned, so nothing vets membership but the invite, every member
> shares one key, and there is no forward secrecy inside the room beyond the operator minting a new invite.
> Removing a member *is* rotating the invite. A spool can rotate a room without a restart, reaching only that
> room's members (S-7.4-21), and the old scope, an ordinary one from then on, ages out on its TTL.
>
> **Why posts stay off the mesh.** A custodial frame folds into the mesh's content digest, which every node
> must compute by identical rules — and a room only some nodes are in can never be one. So a post lives on
> its spool, enters through a door of its own, and the mesh never sees it; the daemon's 500-frame / 24 h
> defaults are the room's whole retention. Receipts take the group's route for the same reason (C-7.4-12): N
> of them per post inside the room would evict the posts out of a room that size, while a sealed tick in the
> pair's DM scope costs the room nothing.
>
> **Several rooms on one spool.** Each invite was already an independent room, so the change is only how a
> HELLO describes them. `commons` cannot become a list, since a decoder that predates the list fails on the
> type, so the list is a new field and `commons` stays as its first entry for those decoders (S-7.4-1,
> S-7.4-15). A member finds its entry by tag rather than by name, since a name is neither unique nor a trust
> boundary, and rather than from the DIGEST, which echoes the bounds (S-6.2-3) but not `attach`, which
> C-7.4-14 needs before any `aput`, and which comes only after subscribing an id the spool may not run.
>
> **Why 8 bytes.** No secret rests on the tag's width: getting the id back from a tag means inverting SHA-256
> over a uniformly random 32-byte input, however much of the output is kept. The width sets only how often
> two tags match by accident. A spool sees a match between its own rooms and refuses to run them (S-7.4-15);
> a rotated room's tag matching another live room's, which no spool can see, has a chance of about R / 2⁶⁴
> on a spool running R rooms. Eight bytes is the digest's width (B-2-7) and keeps an entry small.
>
> **Why two budgets (S-7.4-4).** A room's egress is its push rate times its members, and a spool's is the
> sum of that over its rooms. A per-room budget alone lets a spool's egress grow with every room its operator
> adds; the total bounds the box, and the per-room budget keeps one busy room from spending all of it.
> Neither applies proof of work or strikes, as before. Since no room is shed (S-7.4-3), an operator's
> storage watermark has to hold every room's pinned footprint at once.
>
> **Clients that predate `rooms` (non-normative).** A client that reads only `commons` sees `rooms[0]` on
> every spool. In that room nothing changes. In any other room it holds:
>
> - it takes `rooms[0]`'s name, `attach` and bounds. The spool still pins the room's own bounds (S-7.4-2).
>   With the wrong `attach` it either sends attachment records the room refuses (`err malformed`, answered,
>   so nothing stalls) or never fetches the room's attachments;
> - the reference client's rotation probe (the next note) reads a DIGEST whose `ttlMs` is anything but
>   `commons`'s as a rotated invite. In another room that works only while the room's `ttlMs` equals
>   `rooms[0]`'s; otherwise the client marks a live room stale on every connection, stops subscribing it and
>   tells its user to ask for a new link. A room that really was rotated is still read correctly, since the
>   spool then echoes the probe's own declaration;
> - handed a second room's invite at a relay where it already holds one, a reference client built before this
>   revision reads it as a rotation (`docs/RELAY_INVITE.md` §3): it leaves the first room and drops that room's
>   history, which C-7.4-18 now forbids.
>
> This revision documents that hazard rather than forbidding a second room: a spool cannot tell which
> clients its members run, and the reference client still hides the commons in its release builds
> (Appendix A), so the clients that predate `rooms` are its development and test builds. An operator who
> adds rooms to a spool that already runs one keeps that room first, so it stays `commons`; gives every room
> the first room's `ttlMs` while such clients are to work in the others; and gives a new room's invite only
> to members whose clients read `rooms`.
>
> **Telling a rotated invite (client policy, non-normative).** The id a member derives is never advertised,
> so a rotated invite leaves the old room silent rather than refused. A HELLO carrying `rooms` settles it
> before any `sub`: the room's tag is in the list or it is not (C-7.4-17). A spool sending only `commons`
> runs at most one room and does not say which, and there two answers give it away, both read off rules
> above: a spool running the room answers a `sub` for it with the bounds it pinned (S-7.4-2), so the
> reference client declares the advertised bounds with `ttlMs` one millisecond short and reads a DIGEST whose
> `ttlMs` is anything but the advertised one — an ordinary scope applies, and echoes, what was declared — as
> "not this spool's room"; and a creation gate asked for it (`err pow`, `err quota`) says the same (S-7.4-3).
> Either way the client then stops subscribing that room on that spool for the rest of the connection, so it
> keeps no junk scope alive there, takes no new post in it, and tells its user to ask the operator for the
> new link. Each new connection asks once more, so a slip the operator fixes (a room dropped from the spool's
> configuration, a reverted invite) opens the room again. A HELLO that advertises no room at all reads the
> same way for every room joined there.
>
> **Changing rooms without a restart (S-7.4-21).** HELLO is sent once per connection, so a room list can
> change only between connections. Closing every connection would be a restart by another name, reconnecting
> every member of every room and every private conversation on the spool. Closing none would leave a rotated
> room's members, a removed one included, talking in the old scope until each reconnects of its own accord:
> no record ends a subscription, and the scope itself lives on. A room's members are exactly the connections
> subscribed to its scope, since nobody else holds the id, so closing those reaches them and nobody else, and
> their next HELLO says the room is gone or what it now is. `1001` is the close a spool going away already
> sends, and every client already answers it by reconnecting under its own backoff, so no close code is
> added. Adding a room closes nobody: a connection opened before the room was added learns of it when it
> next connects, and a member handed the new room's invite meanwhile finds its tag absent from that
> connection's HELLO, which the note above reads as for that connection only.
>
> **Why members are contacts (client policy, non-normative).** The invite is the trust boundary the operator
> drew, so the reference client accepts every member it sees in the room as a contact, and bootstraps a DM
> session with each over the §3.5 pair scope — bounded by the intro driver's own cap, eight at a time — so a
> DM between two members rides the same spool the room does. A member's own first DM to another registers
> that intro at once.
>
> **The invite as a link (client policy, non-normative).** The reference client also accepts the relay
> and its room as one tappable link, `https://getknit.app/r#…`, whose body carries the spool URL (token
> included), the same 32-byte secret and the room's name — `docs/RELAY_INVITE.md`, with its own golden
> vectors. A daemon's `commons-invite` SHOULD print that link beside the text invite. Nothing here reaches
> the wire: a spool never sees the link, and no §13 vector is involved. A link names one room, so a spool
> running several has one link per room.

### 7.5 Send-side moderation

An operator who answers for the people on a spool — a school, a workplace, a household — may require
that what members send through it has passed the client's own on-device content screen. The spool
holds ciphertext and can screen nothing itself (§10.2); what it can do is state the requirement in
HELLO, and a conforming client honours it before it seals. The reference daemon exposes it as
`SPOOL_REQUIRE_MODERATION`. The flag is spool-wide: it covers every scope the spool carries, every commons
room included, and no room can opt in or out on its own (B-7.4-20).

| ID          | Requirement                                                                                                                                                                                                                                                                                              |
|-------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **S-7.5-1** | A spool that requires send-side moderation advertises `moderation: true` in HELLO. A spool that does not MUST omit the field; `false` is never sent. Presence is the signal.                                                                                                                             |
| **S-7.5-2** | Nothing else changes at the spool: no record, error code, close code or bound is added, and a spool MUST NOT attempt to infer or enforce compliance — it holds ciphertext and cannot.                                                                                                                    |
| **C-7.5-3** | A client MUST run its send-side content screen on every frame and attachment it *originates* into a scope that any `moderation`-advertising spool carries, and MUST NOT push content the screen flags — to any spool of that scope, not only the requiring one.                                          |
| **C-7.5-4** | The block MUST NOT be overridable by the sender. A client that ordinarily offers a "send anyway" confirmation withdraws it for such a scope.                                                                                                                                                              |
| **C-7.5-5** | Strictest wins: the rule applies while *any* spool the client would push the scope to advertises `moderation`, judged from the HELLOs of the current connections. A client MUST NOT carry a remembered absence past a reconnect.                                                                        |
| **C-7.5-6** | Receive-side behaviour is the recipient's own: what a client does with content it *receives* — hide, blur, reveal — stays under the recipient's setting, and a spool's `moderation` MUST NOT force or forbid it.                                                                                         |
| **C-7.5-7** | Frames a client relays but did not originate — the §9.4 mesh bridge, a §9.1 re-push — are outside the rule: the relaying client may not hold the plaintext, and the originator's client was the one bound.                                                                                               |

> **A request, not an enforcement.** A tampered client can ignore the field exactly as it can skip
> any sender-side check, and no spool can tell. Receive-side screening is what survives a hostile
> sender, which is why C-7.5-6 leaves it in the recipient's hands rather than letting an operator
> switch it off along with the sender's override. What the flag buys is that every *conforming*
> client on the spool refuses the same content the same way, with nothing for a well-meaning sender
> to click past.
>
> **Why strictest wins.** The sender seals a frame once and pushes identical bytes to every spool it
> knows (§1.2, §4.3). A per-spool split — withhold from the requiring spool, deliver to the rest — would
> let one operator's policy silently fork the conversation, with the members who reach it only
> through that spool never learning what they missed.
>
> **Why "originates".** The bridge and the heal loop relay sealed bytes. A relaying member may be
> unable to open them at all, and where it can, the frame was already screened by the client that
> was bound to screen it.

### 7.6 TURN credentials, entitlement tickets and STUN

A spool MAY hand its members short-lived credentials for a TURN server its operator runs, so that two
members whose networks block a direct path can still hold a call. The spool never relays media itself
(S-7.6-10): it signs a credential that the TURN server checks against a secret the two share, the TURN
REST shared-secret scheme coturn's `use-auth-secret` verifies. An operator that gates TURN, or other
capabilities, may also require an **entitlement ticket** and advertise **STUN**. The reference daemon
exposes these as `SPOOL_TURN_*`, `SPOOL_TICKET_*` and `SPOOL_STUN_URLS` (knit-spool ADR 2026-10.bxsg,
knit-spool ADR 2026-10.h6pt).

What a call does with a credential (signalling, ICE, media) is the client's, and outside this protocol.
This section covers what crosses the record layer and the rules that bound it. Identifiers in this section
were drafted before it was written, so its rows are numbered in drafting order, not reading order.

#### Advertisement

| ID          | Requirement                                                                                                                                                      |
|-------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **S-7.6-1** | A spool that issues TURN credentials advertises `turn: true` in HELLO. A spool that does not MUST omit the field; `false` is never sent. Presence is the signal. |
| **S-7.6-2** | A spool MUST NOT advertise `turn` unless it is configured with a TURN secret and at least one TURN URL.                                                          |
| **C-7.6-3** | A client MUST NOT send `turnreq` to a spool that omitted `turn`.                                                                                                 |

> **Why a gate, not a hint.** The §7.3 reasoning, reapplied: an unknown record is skipped, and a skipped
> request is never answered, so a `turnreq` to an older spool would hang until the client's request
> timeout, once per call.

#### Credentials

| Record     | Direction | Fields                                                              | Semantics                                                                             |
|------------|-----------|---------------------------------------------------------------------|---------------------------------------------------------------------------------------|
| `turnreq`  | c→s       | `t, q: Long, host?: String`                                         | Ask for one TURN credential, for the server `host` names (S-7.6-49). Answered by `turncred`, or by `err` |
| `turncred` | s→c       | `t, q: Long, urls: [String], user: String, pass: String, exp: Long` | The credential. `exp` is Unix **seconds**. `urls` are RFC 7065 `turn:`/`turns:` URIs |

`turncred` carries `q` and is itself terminal, as `ahas` is. `not_subscribed`, `rate` and `internal`
cover every refusal, plus `ticket` on a spool that takes entitlement tickets.

| ID           | Requirement                                                                                                                                                                                                                                                                                                                                                               |
|--------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **S-7.6-4**  | A spool MUST refuse `turnreq` with `not_subscribed` on a connection that holds no subscription. The request names **no scope**, and the spool MUST NOT ask for one. On a connection whose HELLO carried `ent`, S-7.6-16 replaces this gate.                                                                                                                              |
| **S-7.6-5**  | A spool MUST rate-limit `turnreq` per connection and per IP, refusing with `rate` and `retryMs`. Suggested: 4 per connection per 10 min, burst 2.                                                                                                                                                                                                                         |
| **S-7.6-6**  | `user = decimal(exp) ‖ ":" ‖ base32lower(random(10))`, and `pass = base64(HMAC-SHA1(turnSecret, UTF8(user)))`.                                                                                                                                                                                                                                                             |
| **S-7.6-7**  | The random suffix MUST be fresh per issue. It MUST NOT be derived from a scope id, an IP, a token or any connection state. A ticketed issue (S-7.6-17) is the one exception.                                                                                                                                                                                               |
| **S-7.6-8**  | `exp = now + turnTtl`. Suggested default 5 min, at most 1 h.                                                                                                                                                                                                                                                                                                               |
| **S-7.6-9**  | A spool MUST NOT log or persist issued credentials. Metrics MAY count issues and refusals.                                                                                                                                                                                                                                                                                 |
| **S-7.6-10** | The spool process MUST NOT relay media. TURN is a separate service that shares only the secret.                                                                                                                                                                                                                                                                            |
| **S-7.6-25** | A spool SHOULD hand out one TURN URL per transport for each TURN server, in this order: `turn:<host>:3478?transport=udp`, then `turns:<host>:<TLS port>?transport=tcp`. A plain `turn:…?transport=tcp` URL adds an allocation per network to every call, and seldom reaches a network that the other two miss.                                                         |
| **C-7.6-11** | A client SHOULD fetch a credential per call, or reuse a cached one only while `exp` is at least 1 h away. It MUST NOT send a credential to its peer or into any frame.                                                                                                                                                                                                    |
| **C-7.6-12** | A client SHOULD request from every spool of the DM scope that advertises `turn` and is connected, and SHOULD offer relay candidates from at most two TURN servers, to bound ICE checks. C-7.6-53 refines this: where a credential comes from a spool that sent `turnHosts`, the client offers one TURN server.                                                                |
| **C-7.6-26** | A client SHOULD prune its relay allocations once one is ready: on each network, a relay that ranks below the best ready one (relay protocol first, UDP over TCP over TLS, then IPv6 over IPv4) is released. This refines C-7.6-12, which still asks up to two spools. With one spool, a pruned call holds about one allocation per network; ties are kept. |

> **Why no scope.** Asking for a credential "for scope S" would tell the spool which conversation is
> calling, a fact it otherwise never learns. Holding *some* subscription is the whole gate: it costs a
> squatter a PoW stamp (§8) and admits any member of any conversation the spool carries. On a private
> spool, the `k` token (S-7.1-3) already gates the connection, so TURN inherits that gate.
>
> **Why minutes, not hours.** coturn checks a REST credential's expiry only when a session first
> authenticates, which is its Allocate; refreshes reuse the cached key (4.18.0, `check_stun_auth`). So
> `exp` bounds when a credential can *start* relaying, not how long a call lasts, and a few minutes is
> enough for ICE to allocate. The flip side: an allocation refreshed past `exp` lives on, so what a leaked
> or farmed credential is worth is bounded by the TURN server's quotas, not by `exp`.
>
> **Why HMAC-SHA1.** It is what coturn, and every TURN server implementing the REST scheme, verifies. It
> is not a choice this protocol makes, and a short-lived credential needs nothing from it beyond a MAC.
>
> **Why prune (C-7.6-26).** Unpruned, a phone keeps an allocation for every network, address family and
> TURN URL it tries, for the length of the call: two URLs on a phone with Wi-Fi and mobile data, each with
> IPv4 and IPv6, make about 8. Those count against the TURN server's per-user and total quotas.
>
> **The TURN server is the operator's.** Its quotas, bandwidth caps and denied peer ranges bound what any
> credential holder can do with it, and on a public spool anyone can get a credential. The reference
> daemon's deployment guide (knit-spool `HOSTING.md`) gives a starting configuration. Without a
> `denied-peer-ip` list covering loopback, private and link-local ranges, the relay reaches the host's own
> network.

#### Several TURN servers

A spool MAY sign for up to four TURN servers, each with its own URLs and its own secret, so that a fleet of TURN
boxes adds capacity instead of mirroring one box. The phone picks one per call, by the latency it measures from where
it is, from the list the spool names (ADR 2026-10.pfzn, knit-spool ADR 2026-10.u5f4). **Server 1** is the server a
spool had before it named more, and the one every older client still gets. The reference daemon takes servers 2 to 4 as
`SPOOL_TURN_2_*` to `SPOOL_TURN_4_*` beside `SPOOL_TURN_*` (`docs/VOICE_CALLS.md` §2.3).

Three terms, each read from a server's URLs:

- Its **UDP URL** is the first of its URLs whose scheme is `turn:` (not `turns:`) and whose `transport` is `udp` or
  absent (RFC 7065 §3: UDP is the default).
- A URI's **host** is its host part, compared case-insensitively. An IPv6 literal keeps its brackets.
- Its **entry** is `host:port` of its UDP URL: the host lowercased, the port as written, or 3478 where the URI leaves
  it out. `turn:US-West.turn.example?transport=udp` gives `us-west.turn.example:3478`, and
  `turn:[2001:DB8::7]:3479` gives `[2001:db8::7]:3479`.

| ID           | Requirement                                                                                                                                                                                                                                                                                                                                                               |
|--------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **S-7.6-48** | A spool that advertises `turn` sends `turnHosts: [String]` beside it: the entry of each of its servers that has a UDP URL, in server order, 1 to 4 entries, all distinct. It omits `turnHosts`, never sending `[]`, when no server has a UDP URL, which can only be one server whose URLs are all `turns:` or `transport=tcp`, and MUST NOT send it without `turn`. A spool with two or more servers MUST give every one a UDP URL, and URLs that name one host, a host no other server's URLs name, so that `turnHosts` lists them all and an entry names exactly one server. The reference encoders write `turnHosts` after every other HELLO key (§13 `helloSpoolTurnHosts`). |
| **S-7.6-49** | A `turnreq` MAY carry `host: String`. A `host` byte-for-byte equal to an entry of this spool's `turnHosts` selects that server. A spool MUST answer an absent or unmatched `host`, and any `host` on a spool that sent no `turnHosts`, from server 1: never with an error and never as a strike. A `host` that is not a text string makes the record malformed, as a mistyped field always has. A spool that predates `host` ignores it (B-2-2) and answers from its one server. |
| **S-7.6-50** | `turncred` keeps its form. Its `urls` are the selected server's URLs only, as configured and in their order, and `pass` is signed under that server's secret (S-7.6-6). `user` follows S-7.6-6, S-7.6-7 and S-7.6-17 as for one server, so a ticketed holder's suffix is the same on every server, and `exp` follows the one `turnTtl` (S-7.6-8). S-7.6-5's budgets are shared: one per connection, one per address and one per holder, whatever `host` asks for. |
| **C-7.6-51** | A client asking a spool that sent `turnHosts` SHOULD name, in `host`, the entry it ranks best from that spool's list. It ranks entries by ascending score (C-7.6-52), and entries within 10 ms of the best score keep the spool's order. An entry that never answered goes after every one that did, in the spool's order. An entry whose allocation was refused (C-7.6-54) goes last for 5 minutes. With no score yet, the spool's order stands. A client reads which server a credential is for from the entry of its `urls`' UDP URL. |
| **C-7.6-52** | A client measures the union of `turnHosts` over its connected spools that would issue it TURN, each entry once: a spool that gates `turnreq` (bit 0 of `entGates`) where the client holds a ticket with bit 0 of `fl`, or one that does not gate it. It sends STUN Binding requests (RFC 8489: 20 bytes, no attributes) over UDP to the entry's host and port, on the default network, and MUST NOT use ICMP: three per entry, 200 ms apart, each with a 1 s timeout. It accepts only a Binding success response with the request's transaction ID and an XOR-MAPPED-ADDRESS. The score is the least accepted round-trip time; an entry with none never answered. It measures when the default network changes, and when a HELLO brings an entry not yet measured on this network, and never while a call waits. It keeps one ranking, for the current network, drops it when the network changes and never stores it with a network's name; a refusal mark (C-7.6-54) keeps its 5 minutes across a network change. It MUST NOT log, store or send the mapped address. |
| **C-7.6-53** | When at least one of a call's TURN credentials comes from a spool that sent `turnHosts`, a client SHOULD hand its ICE agent exactly one TURN server: of those credentials, the one whose server ranks best, and drop the rest unused. Across spools, the lowest score ranks first; within 10 ms of it, the credential from the spool asked first in C-7.6-12's order (a ticketed spool first, C-7.6-21); and a measured server ranks before an unmeasured one. Without such a credential, C-7.6-12 applies as before. "Relay all calls" (`docs/VOICE_CALLS.md` C-3.7-3) uses the same single server, and STUN gathering (C-7.6-20) is unchanged. This refines C-7.6-12's "at most two". |
| **C-7.6-54** | An allocation on the chosen server refused with 486 (Allocation Quota Reached) or 508 (Insufficient Capacity) marks that server refused (C-7.6-51), whenever the refusal arrives. A side of a call moves on only while its own description has not been sent, its OFFER for the caller and its ANSWER for the callee: if a refusal arrives before then and the chosen server has given that side no relay candidate, the side SHOULD gather afresh on the next server in its ranking, from a credential already in hand or else a new `turnreq` naming it, drop the refused gathering, and send its description from the new one, as the ordinary first OFFER or ANSWER of the same call. That description leaves about one gather window late, and the peer sees nothing different. A client does this at most once per call; each side does it independently. After its description has left, a side does not move on: the call connects on the peer's relay or a direct path, or fails as it would have. |

> **Why one box per call.** libwebrtc allocates on every TURN URL it is handed, so a phone handed two boxes holds
> allocations on both for the length of the call, and a second box mirrors the first instead of adding to it. It also
> ranks relay candidates by type and transport before round-trip time, so it would not reliably settle on the nearer
> box. One box per call is what lets a fleet grow past what one box can hold. A credential the phone
> drops costs the box nothing: coturn spends nothing on it until an Allocate.
>
> **Why the phone measures.** Where a spool is says nothing about where the phone is: one spool serves phones on three
> continents. GeoIP is poor for mobile carriers, whose addresses sit behind carrier-grade NAT far from the phone, and
> latency-steered DNS or anycast is not on offer from every host. A STUN Binding goes to the port media will use,
> coturn answers it without a credential, and it costs at most twelve 20-byte packets per spool per network change.
> ICMP is blocked on many mobile networks and measures a different path. The measuring runs before a call, never
> during one, because a call is waiting. Its price is that a phone that would ask for TURN shows the boxes its address
> on each network change, calling or not (§10.1); a phone no spool would issue TURN measures nothing.
>
> **Why server 1 is the fallback.** An absent or unknown `host` gets the server every client got before `turnHosts`
> existed. So an older client keeps today's box, a client whose ranking is empty still gets a credential, and a `host`
> naming a server the spool has since dropped costs no refusal: a call is waiting, and a credential for the default box
> beats an error. The operator orders the list, so server 1 is the box it meant for the spool's own region, not the
> nearest one to any phone.
>
> **Why only before the description leaves (C-7.6-54).** A session reads its TURN servers once, as it starts gathering:
> in libwebrtc (m150), a changed server set takes effect only through new ICE credentials, which an ICE restart brings,
> and an answerer cannot restart, because only an offer carries them. A side that has not yet sent its description can
> gather afresh, and the peer never sees the first attempt. A refusal normally lands well inside that window: the relay
> phase starts 50 ms into gathering, and the 486 or 508 comes two round trips later: the first Allocate draws the
> server's 401, the second its refusal. Later, the only way to change servers would be a restart before the call connects, which
> `docs/VOICE_CALLS.md` C-3.8-2 and C-3.8-4 do not allow, and which a callee could never send. A server that has
> already given a side a relay candidate is not left: the refusal of a second allocation there marks it, and the relay
> it gave stays in the call.

#### Entitlement tickets

A **ticket** is an Ed25519 grant that an issuer signs and the spool checks with only the public half, so
the spool can tell a ticket holder from anyone else without holding an account. Which capabilities need
a ticket is the operator's choice, advertised in HELLO as `entGates`. How a client obtains a ticket is
between it and the issuer the operator names: the spool sees only the ticket.

| Record | Direction | Fields                                  | Semantics                                                         |
|--------|-----------|-----------------------------------------|-------------------------------------------------------------------|
| `ent`  | c→s       | `t, q: Long, tk: bstr, sig: bstr(64)`   | Present a ticket. Answered by `ok`, or by `err ticket` with `msg` |

```
Ticket {                 // tk: the house CBOR (§2), every field but ab and am required, unknown keys ignored
    v:   1
    kid: bstr(8)         // SHA-256(raw Ed25519 public key)[0..8]
    aud: String          // the one spool it is good for, by one of its names (S-7.6-47)
    nbf: uint            // Unix seconds
    exp: uint            // Unix seconds, exp - nbf <= 48 h
    ps:  bstr(16)        // the holder's pseudonym for the day, opaque to the spool
    fl:  uint            // bit 0: may ask for TURN; bit 1: may upload attachments;
                         // bit 3: may cast, and unlocks casts for the scope (§7.7). Bit 2 is reserved.
    ab:  uint?           // upload budget in bytes for this pseudonym's day; absent: the spool's own
    am:  uint?           // largest attachment |A| in bytes this ticket may aput, in whole chunks;
                         // absent: the spool's own
}
sig = Ed25519(issuer key, "knit/spool/v1/ticket" ‖ tk)
```

The same bits name the gates in `entGates`: bit 0 gates `turnreq`, bit 1 gates `aput`, bit 3 gates `cast`.

The keys are written in the order above, each optional one only when it is set, so a ticket's map has 7, 8 or 9
entries. `am` is in bytes of `A`, the end-to-end sealed attachment that `total` counts (§4.5); an `am` below
`aChunkBytes`, `0` included, admits no `aput` at all, and a negative one is `malformed`. It can only lower a limit: an
attachment within it still meets the spool's own (S-6.5-3). Where `files` is not gated, a spool ignores it.

| ID           | Requirement                                                                                                                                                                                                                                                                                                                                                                                       |
|--------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **S-7.6-13** | A spool configured with a ticket key advertises `ent: true` in HELLO; one that is not MUST omit it. Beside `ent` it sends `entGates: uint`, the `fl` bits it requires a ticket for; a client that sees `ent` without `entGates` reads it as 9 (bits 0 and 3). A spool that advertises STUN puts a non-empty `stun: [String]` of `stun:`/`stuns:` URIs in HELLO, with no credential.               |
| **S-7.6-14** | On `ent`, a spool MUST refuse with `err ticket` and a `msg` of `malformed`, `key`, `signature`, `audience`, `early` or `expired` unless `tk` decodes, `kid` names its key, `sig` verifies, `aud` is one of its own names (S-7.6-47), and `nbf - 300 s <= now <= exp + 300 s`.                                                                                                                                             |
| **S-7.6-47** | A spool's own names are the host names its members reach it by: one, or two while it is being renamed and both reach it, its old name and its new. A ticket naming any of them is its own. HELLO names none of them. Once a spool drops a name, it refuses a later `ent` for that name with `audience`, and a ticket a connection already holds stays held (S-7.6-15).                                                    |
| **S-7.6-15** | An accepted ticket binds to the connection until it expires, and a later accepted `ent` replaces it. A refused `ent` MUST leave an earlier ticket in place, and is never a strike.                                                                                                                                                                                                              |
| **S-7.6-16** | On a connection whose HELLO carried `ent` with bit 0 in `entGates`, `turnreq` needs a live ticket with bit 0 of `fl`, else `err ticket` with `msg` `missing`, `expired` or `flags`. With one, no subscription is needed. S-7.6-5's limits still apply.                                                                                                                                          |
| **S-7.6-17** | A ticketed credential's suffix is `SHA-256("knit/spool/v1/turn-user" ‖ ps)[0..10]`, so every issue under one pseudonym shares it, and the TURN server's per-user quota counts the holder, not the credential.                                                                                                                                                                                  |
| **S-7.6-18** | A spool MUST NOT log or persist a ticket or a pseudonym. Metrics MAY count acceptances and refusals by `msg`.                                                                                                                                                                                                                                                                                    |
| **C-7.6-19** | A client that holds a ticket for a spool sends `ent` right after HELLO when the spool advertised `ent`, and again before the ticket expires. It MUST NOT retry a refused ticket on every round.                                                                                                                                                                                                  |
| **C-7.6-21** | A client that holds a ticket for a spool SHOULD ask that spool for TURN on every call, whether or not the DM scope is subscribed there; this refines C-7.6-12.                                                                                                                                                                                                                                    |
| **S-7.6-22** | On a connection whose HELLO carried `ent` with bit 1 in `entGates`, `aput` needs the uploading connection's own live ticket with bit 1 of `fl` and budget left, else `err ticket` with `q`, `scope` and a `msg` of `missing`, `expired`, `flags`, `size` or `budget`. Another subscriber's ticket never admits it. The budget is `min(ab, the spool's own)` bytes per pseudonym, charged only for chunks stored, at the size the spool charges them. A refusal is never a strike. |
| **S-7.6-31** | On a connection whose HELLO carried `ent` with bit 1 in `entGates`, an `aput` whose `total` exceeds `⌊am / aChunkBytes⌋` under the uploading connection's ticket gets `err ticket` with `q`, `scope` and `msg` `size`. It is checked on every chunk, a re-sent one included, and is never a strike. Nothing is stored or charged. A spool answers `not_subscribed` and `malformed` first, then S-7.6-22's `missing`, `expired` or `flags`, then `size`, then `budget`. |
| **S-7.6-23** | A ticket never gates `aget`: a member without one fetches every attachment a member with one stored.                                                                                                                                                                                                                                                                                             |
| **C-7.6-24** | A client without a files ticket for a spool whose `entGates` has bit 1 does not offer to send attachments through it, and still fetches the ones it receives. After `budget` it does not upload there again under that ticket's pseudonym (`ps`).                                                                                                                                                |
| **C-7.6-32** | A client holding a files ticket with `am` does not send through that spool an attachment whose `total` exceeds `⌊am / aChunkBytes⌋`. A `size` refusal says only that this attachment is too large for that relay: it locks no upload there and marks no pseudonym spent. |
| **C-7.6-30** | A client reads each gate from its own bit of `entGates` (S-7.6-13): `turnreq` needs a ticket only under bit 0, `aput` only under bit 1, a cast only under bit 3. A gate the HELLO doesn't name needs no ticket, whatever the spool's `ent`.                                                                                                                                                     |

C-7.6-27 to C-7.6-29, and C-7.6-33 to C-7.6-46, are reserved here. They number a client's exchange with a ticket
issuer, which is outside this protocol and is specified in `docs/VOICE_CALLS.md` §2.6; a new requirement in this
section takes the next number neither document uses.

> **Why a spool may answer to two names.** A client holds a ticket only when its `aud` is the host it dialled
> (`docs/VOICE_CALLS.md` §2.6), and installed apps keep dialling a spool's old name until each one moves. So a
> rename cannot happen in one step: for a while the spool sees tickets for both names, and refusing either would
> cut off the members still on it. An issuer that derives `ps` from `aud`, as the reference one does (knit-spool
> ADR 2026-10.bxsg), gives one ticket key a pseudonym per name, so every bound kept per pseudonym (S-7.6-17's TURN
> quota, S-7.6-22's budget) counts that holder twice until the old name is dropped. Drop it before the old name
> reaches another spool, or that spool's tickets are good here too.
>
> **Why one ticket per connection.** The spool already ties a connection to every scope it subscribes,
> so a ticket on each record would buy no unlinkability and cost a signature check per record. The
> pseudonym does let the spool link one holder's connections across addresses within a day;
> blind-signed tickets are the later answer if that becomes a concern (§11).
>
> **Why the suffix is hashed.** coturn's `user-quota` counts the part of the username after the colon
> (4.18.0, `get_real_username`), so a stable suffix per pseudonym is what makes a quota per holder
> possible. Hashing it keeps the spool-side pseudonym out of the TURN server's logs.
>
> **Why only the uploader's ticket admits an upload.** TURN and casts let one ticket holder unlock a
> conversation, because a call or a walkie-talkie that only one side can use is broken. Attachments are
> not: a member without a ticket still receives every one. A rule under which sending works in some
> conversations and not others, for reasons the sender cannot see, would need explaining in every client.
>
> **Why the budget is per day, not a storage cap.** The pseudonym changes daily, so a holder keeps at most
> `ab × (⌈retention / 1 day⌉ + 1)` bytes, where retention is the scope's `ttlMs`: 3 × `ab` at the 48 h
> default. An exact cap would need a stable account handle on every attachment, which would let the spool
> link one holder's uploads across days. The storage watermark (S-6.4-5) still bounds the disk.
>
> **Why `am` is in bytes and rounds down.** `ab` and a spool's own attachment limits are bytes, and bytes outlive a
> change of `aChunkBytes`. `am` is a cap, so a spool never admits more than `am` bytes of `A` under it, and an issuer
> can name the value it means: at `am` = 262,144 the limit is 5 chunks, which holds an `A` of up to 245,760 B, a
> plaintext of up to 245,732 B once §4.5's 12 B nonce and 16 B tag are added. Rounding up would admit a sixth
> chunk. The spool's own `maxAttachBytes` rounds up because it answers another question, whether an attachment can
> fit a scope at all (S-6.5-3).
>
> **Why `size` is checked on every chunk.** Chunks of one `aid` may arrive on different connections under different
> tickets, because the store keys them by scope, `aid` and index alone. Every `aput` carries `total`, and it must
> equal the held one, so the check costs a comparison.
>
> **Why `size` locks nothing.** `missing`, `expired` and `flags` say this phone may send no attachment there, and
> `budget` that it may send no more today. `size` says only that this one is too large: a smaller one goes up, and
> the ticket's TURN and casts are untouched.
>
> **No allocation or bandwidth claim.** A ticket carries none, because neither the spool nor the TURN
> server could keep the promise per holder: coturn's quotas are one number for the whole server.

#### STUN

A member with no TURN credential can still learn its own public address from a STUN server, and the
address is what lets a peer's relay reach it: coturn keys a relay's permissions on IP alone, so a member
that offers only private host addresses cannot be reached through its peer's relay. S-7.6-13 puts the
list in HELLO.

| ID           | Requirement                                                                                                                                  |
|--------------|----------------------------------------------------------------------------------------------------------------------------------------------|
| **C-7.6-20** | A client SHOULD gather from every `stun` URI its connected spools advertise, on every call, whether or not it obtained a TURN credential. |

> **Why STUN rides HELLO.** A caller without a credential gathers before any answer arrives, so a STUN
> URI carried in its peer's signalling would come too late. coturn answers STUN without a credential,
> so advertising it costs the operator nothing a TURN allocation would.

### 7.7 Casts

Some traffic is live or worthless: a push-to-talk voice chunk, streamed about twice a second, that no
member needs a minute later. A stored blob is the wrong carrier for it. Each one costs a digest entry, an
eviction, a tombstone, a place in every listing and a pull per member per heal round, and two a second
push a scope's real history out within minutes. A **cast** is one sealed frame that the spool hands to
the scope's other live subscribers and keeps nothing of. The reference daemon exposes it as
`SPOOL_RATE_CASTS`, `SPOOL_MAX_CAST` and `SPOOL_RATE_CASTS_TOTAL` (knit-spool ADR 2026-10.3wdy).

| Record  | Direction | Fields                                  | Semantics                                                                                                                                            |
|---------|-----------|-----------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------|
| `hello` | s→c       | `…, cast: { maxBytes: Int, rate: Int }` | Present when the spool fans out casts: `maxBytes` caps a cast's `data`, `rate` is casts per second per connection, with a burst of four times that |
| `cast`  | c→s       | `t, scope: bstr32, data: bstr`          | One sealed frame for the scope's other subscribers. No `q`, and never answered                                                                     |
| `cast`  | s→c       | `t, scope: bstr32, data: bstr`          | The same record, relayed unchanged to every other subscriber of the scope, caster excluded                                                         |

| ID           | Requirement                                                                                                                                                                                                                                                                                       |
|--------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **S-7.7-1**  | A spool that fans out casts advertises `cast` in HELLO; one that does not MUST omit it. Presence is the signal.                                                                                                                                                                                  |
| **S-7.7-2**  | A spool MUST NOT answer a cast, with `ok` or with `err`, whatever becomes of it. This is one of B-7.1-8's two exceptions, client records that carry no `q`; the other is a sig (S-7.8-2).                                                                                                        |
| **S-7.7-3**  | A cast is fanned out only when its connection holds a `sub` for the scope, its `data` is at most `maxBytes`, it is within the per-connection, per-IP and spool-wide budgets, the scope is not the commons, and the ticket rule (S-7.7-6) holds. Anything else is dropped, and MAY be counted. |
| **S-7.7-4**  | A spool MUST NOT store a cast or let one touch a stored scope: no blob, digest fold, tombstone, listing, `maxScopes` hold, creation gate or disk write. A cast for a scope the store has shed still fans out while subscribers hold the scope.                                                  |
| **S-7.7-5**  | Fan-out is best-effort, and a dropped copy MUST NOT count toward the slow-consumer close: a subscriber whose channel is full loses that cast and nothing else.                                                                                                                                   |
| **S-7.7-6**  | On a connection whose HELLO carried `ent` with bit 3 in `entGates`, a cast fans out only while some live subscriber of its scope on this spool holds an accepted ticket with bit 3 of `fl`: the caster first, then the others. Liveness and skew are S-7.6-14's. A spool without a ticket key admits any subscriber's cast. |
| **S-7.7-7**  | A dropped cast MUST NOT be a strike. A flood still pays the per-record budget that every record pays, and that budget strikes.                                                                                                                                                                   |
| **S-7.7-8**  | A spool MUST NOT log or persist a cast, the scope it names, a ticket or a pseudonym. Metrics MAY count casts, copies fanned out and drops by reason.                                                                                                                                             |
| **C-7.7-9**  | A client MUST NOT cast to a spool whose HELLO omitted `cast`, and MUST keep within its `maxBytes` and `rate` unprompted, because a refusal is silent. On a spool whose `entGates` has bit 3, it casts only while it holds a cast ticket there, or its peer has said in the conversation that it holds one (for a group's cast, a member of its call, in its HERE). A group call's HERE or LEAVE beacon (`docs/VOICE_CALLS.md` C-3.15-20) alone may be cast there without either: the spool carries it while some subscriber of the scope holds a cast ticket (S-7.7-6) and drops it silently otherwise (S-7.7-7), so a call started by a member without a ticket still reaches a member who holds one (ADR 2026-12.f92p's amendment of 2026-12-05). |
| **C-7.7-10** | A client casts only into a scope whose SUB that spool has answered.                                                                                                                                                                                                                              |
| **C-7.7-11** | Every cast is signed: its `sig` is the Ed25519 frame signature over `signed` (§4.1), whatever the same frame's radio copy carries.                                                                                                                                                               |
| **C-7.7-12** | The seal is the one below: its own version byte, nonce label and aad, the plaintext padded to a multiple of 128 bytes. An opener refuses any plaintext but the canonical one: whole blocks, a nonzero length inside them, at most one block of padding, all of it zero.                         |
| **C-7.7-13** | The cast set, in one of two forms, never on a pair scope (§3.5) or the commons: on a pair's own DM scope, `type = talk`, no group, sender and recipient the scope's two members in the direction of travel; or, where the client runs group mesh calls with group casts on (`docs/VOICE_CALLS.md` C-3.15-20, ADR 2026-12.f92p), on a group's own scope, `type = gcall` naming that group (never a lane invite, whose payload opens with `0x02`) or `type = gtalk` naming none, addressed to nobody, from a member of the scope's founding roster (another member on the way in, the caster on the way out). Then the signature verifies against the pinned sender key (C-4.4-1's step). Nothing else is sealed into a cast or accepted out of one; a client without group casts accepts the DM form alone. |
| **C-7.7-14** | A received cast re-enters delivery as a frame for this device alone (`ttl = 0`, `relay = false`): never through §9.4, and never custodied, accounted (§9.6), quarantined (§9.3) or taken as presence. A cast that fails is dropped and forgotten.                                                |
| **C-7.7-15** | One frame may arrive over the radios and from several spools at once. The receiver keeps the first copy by frame id.                                                                                                                                                                            |

```
pt    = sig(64) ‖ u16be(|signed|) ‖ signed ‖ 0x00…              // padded to a multiple of 128 bytes
nonce = HKDF(ikm = nonceKey, info = "knit/scope/v1/cnonce" ‖ SHA-256(pt), L = 12)
aad   = "knit/scope/v1/cast" ‖ scopeId                            // 50 bytes: a frame's is 45, a chunk's 52
data  = 0x04 ‖ nonce(12) ‖ AES-256-GCM(key = sealKey, nonce, pt, aad)
```

`sealKey` and `nonceKey` are the scope's own (§4.2). `talk` is the frame type of a walkie-talkie chunk,
which the reference client adds with its client half of this section (Appendix A). A 480 ms voice chunk's frame is about 693 bytes, so
its plaintext pads to 768 and its cast is 797 bytes: about 1.7 KB/s at two a second.

> **Why no answer.** A scoped `err` with no `q` reads as a refused `sub` (§7.2), and a client would drop
> the conversation. A `q` would put an ack, a pending request slot and the silent-request strike (C-9.1-4)
> on every chunk. A chunk is live or lost, and HELLO already states every bound a refusal could have
> named.
>
> **Why a seal of its own.** With `0x04` and its own aad, a cast never opens as a frame blob (§4.3) or a
> chunk (§4.5), and neither of those opens as a cast. So nothing can slip a custodial frame into the one
> lane that skips custody and the digest, or a cast into a scope's digest. It is deterministic for §4.3's
> reason, though nothing dedups a cast: the same frame cast to two spools is the same bytes.
>
> **Why signed when the radio copy is not.** §4.4's invariant holds on this plane too: every frame the
> Internet carries is checked against the pinned key before any ratchet work. The 64 bytes land only on
> the spool's copy, which has no radio airtime budget to keep.
>
> **Why one ticket holder unlocks the scope.** As one holder is enough for TURN. A ticket on every caster would make
> a free member's walkie-talkie one-way. It ties the holder's pseudonym to nothing the spool had not already
> tied it to.
>
> **Why `push` with a marker was rejected.** An older spool ignores an unknown key (B-2-2) and stores the
> chunk. The HELLO gate is what makes an unstored lane safe to add.

### 7.8 Signals

A **sig** is a cast's lane (§7.7) opened to every phone: one sealed frame the spool hands to a scope's other live
subscribers and keeps nothing of, with no ticket in the way. It carries what is worth something only now and to
anyone in the conversation, so it cannot sit behind a payment the way a voice stream can. The first signal was a
typing cue, and a direct link's offer and answer joined it; the lane is sized and specified so that later kinds join
it by revising the signal set (C-7.8-13) alone, with no new record or HELLO key. The reference daemon exposes it as `SPOOL_RATE_SIGS`, `SPOOL_MAX_SIG` and
`SPOOL_RATE_SIGS_TOTAL` (knit-spool ADR 2026-10.2q49); the reference client's half is ADR 2026-10.97vs.

| Record  | Direction | Fields                                 | Semantics                                                                                                                                       |
|---------|-----------|----------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------|
| `hello` | s→c       | `…, sig: { maxBytes: Int, rate: Int }` | Present when the spool fans out signals. `maxBytes` caps a sig's `data`. `rate` is sigs per second per connection, with a burst of four times that |
| `sig`   | c→s       | `t, scope: bstr32, data: bstr`         | One sealed frame for the scope's other live subscribers. No `q`, and never answered                                                             |
| `sig`   | s→c       | `t, scope: bstr32, data: bstr`         | The same record, relayed unchanged to every other subscriber of the scope. The sender's connection is excluded                                  |

The record type and the HELLO key are both `sig`. In a HELLO the key is declared last, after `turnHosts`.

| ID           | Requirement                                                                                                                                                                                                                                                                                                                    |
|--------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **S-7.8-1**  | A spool that fans out sigs advertises `sig` in HELLO. One that does not MUST omit it: a `rate` of 0 means omitted.                                                                                                                                                                                                            |
| **S-7.8-2**  | A spool MUST NOT answer a sig, with `ok` or with `err`. It tells nobody whether a sig reached anyone. With casts, sigs are B-7.1-8's two exceptions to the `q` rule.                                                                                                                                                          |
| **S-7.8-3**  | A sig is fanned out only when its connection holds a `sub` for the scope, its `data` is at most `maxBytes`, it is within the per-connection, per-address and spool-wide sig budgets (which are separate from the cast budgets), and the scope is not the commons. Anything else is dropped, and MAY be counted.               |
| **S-7.8-4**  | No ticket gates a sig. A spool fans one out whatever its `ent`, its `entGates` or the connection's ticket. `entGates` has no bit for it.                                                                                                                                                                                      |
| **S-7.8-5**  | A spool MUST NOT store a sig or let one touch a stored scope, as S-7.7-4 says for casts.                                                                                                                                                                                                                                      |
| **S-7.8-6**  | Fan-out is best-effort. A dropped copy MUST NOT count toward the slow-consumer close.                                                                                                                                                                                                                                         |
| **S-7.8-7**  | A dropped sig MUST NOT be a strike. The per-record budget every record pays still applies to it.                                                                                                                                                                                                                              |
| **S-7.8-8**  | A spool MUST NOT log or persist a sig or the scope it names. Metrics MAY count sigs, copies fanned out and drops by reason.                                                                                                                                                                                                    |
| **C-7.8-9**  | A client MUST NOT send a sig to a spool whose HELLO omitted `sig`. It MUST keep within `maxBytes` and `rate` unprompted, because a refusal is silent. It clamps `maxBytes` to `maxRecord` and `rate` to 100, as for casts.                                                                                                     |
| **C-7.8-10** | A client sends a sig only into a scope whose SUB that spool has answered.                                                                                                                                                                                                                                                     |
| **C-7.8-11** | Every sig is signed: its `sig` is the Ed25519 frame signature over `signed` (§4.1).                                                                                                                                                                                                                                           |
| **C-7.8-12** | The seal is the one below. An opener refuses any plaintext but the canonical one, by C-7.7-12's rule.                                                                                                                                                                                                                         |
| **C-7.8-13** | The signal set is a `typing` frame in one of two forms: on the pair's own DM scope, never a pair scope (§3.5), naming no group, with sender and recipient the scope's two members in the direction of travel; or on a group's scope (§3.3), its group that scope's group and its sender a member. It is also a `link` frame, a direct link's offer or answer (the reference client's ADR 2026-10.a5yj), in the DM form alone. Never the commons or a bridged room. The signature verifies against the pinned sender key. Nothing else is sealed into a sig or accepted out of one. A later revision adds kinds, and a receiver drops a kind it does not know. |
| **C-7.8-14** | A received sig re-enters delivery for this device alone (`ttl = 0`, `relay = false`). It never goes through §9.4, and is never custodied, accounted (§9.6), quarantined (§9.3) or taken as presence (the reference client's ADR 2026-10.fw8g). A sig that fails is dropped and forgotten, and does not mark its frame id as seen. |
| **C-7.8-15** | The same frame may arrive over the radios and from several spools. The receiver keeps the first copy by frame id.                                                                                                                                                                                                             |
| **C-7.8-16** | A sig never replaces a stored frame. Anything that has a stored form goes up as it does today, and a sig of it may only go alongside.                                                                                                                                                                                          |
| **C-7.8-17** | A `link` frame goes as a sig alone, through every spool whose HELLO advertised `sig`. It never goes as a cast, and a spool that does not advertise `sig` carries none: a client offers no link through it. The receiver keeps the first copy by frame id (C-7.8-15). |

```
pt    = sig(64) ‖ u16be(|signed|) ‖ signed ‖ 0x00…              // padded to a multiple of 128 bytes
nonce = HKDF(ikm = nonceKey, info = "knit/scope/v1/snonce" ‖ SHA-256(pt), L = 12)
aad   = "knit/scope/v1/sig" ‖ scopeId                             // 49 bytes: a cast's is 50, a frame's 45
data  = 0x05 ‖ nonce(12) ‖ AES-256-GCM(key = sealKey, nonce, pt, aad)
```

`sealKey` and `nonceKey` are the scope's own (§4.2). A typing cue's group lives where every port puts it, in its
payload's `groupId`; its envelope names no roster. A DM cue is about 140 bytes, so its plaintext pads to 256 and its
sig is 285 bytes: about one every 8 s while a person types, the cadence the reference client sends radio cues at.

> **Why no ticket.** Typing is messaging, and messaging over the Internet stays free. A cue is worth something only
> to the people in the conversation at that moment, so a gate would not sell anything; it would only make a free
> phone's conversations quieter. The lane's own budgets, per connection, per address and spool-wide, are what bound
> it, and at a cue every 8 s per typist they sit far above honest use.
>
> **Why no answer.** S-7.7-2's reasons hold unchanged: a scoped `err` with no `q` reads as a refused `sub`, and a `q`
> would put an ack, a pending slot and the silent-request strike (C-9.1-4) on a frame that is live or lost. An answer
> would also tell the sender whether anyone was there, which a typing cue should not learn.
>
> **Why a seal of its own.** With `0x05` and its own aad, a sig never opens as a cast, a frame blob or a chunk, and
> none of those opens as a sig. The record type already names the lane, but the seal is what makes that hold end to
> end: nobody can lift a cast off a ticketed lane (S-7.7-6) and replay it through the free one, or move a sig into a
> scope's digest, whatever a later signal set admits.
>
> **Why not casts.** A spool that sells casts gates the whole lane behind a ticket (S-7.7-6), and the cast set is a
> walkie's `talk` frame on a DM scope alone. Widening it would have put typing behind a payment on every spool that
> takes one, and opening casts to every phone would have given away the walkie the ticket pays for.

## 8. Proof of work [Both]

Stateless Hashcash, the Nostr NIP-13 family, over data both sides already share. No server challenge
round-trip.

```
input   = "knit/spool/v1/pow" ‖ scopeId(32) ‖ u64be(day) ‖ u64be(n)
valid   ⇔ leadingZeroBits(SHA-256(input)) ≥ powBits           // powBits from HELLO; 0 = off
day     = floor(unixMillis / 86 400 000)                       // UTC day number
```

| ID        | Requirement                                                                                                                                                                                                                               |
|-----------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **S-8-1** | A spool MUST accept `day ∈ {today − 1, today, today + 1}` and no wider.                                                                                                                                                                   |
| **S-8-2** | A spool SHOULD cache accepted `(scopeId, day)` pairs.                                                                                                                                                                                     |
| **B-8-3** | The stamp binds no spool identity.                                                                                                                                                                                                        |
| **C-8-4** | A client SHOULD send a stamp only for a scope the spool refused `pow` on a request that carried none, and then at once, unparked: a spool asks only for a scope it does not hold (S-6.4-2). A stamp it refuses is parked as C-9.1-5 says. |

> **Why no spool binding.** Spools have no protocol identity beyond a URL, so there is nothing sound
> to
> bind to, and the per-scope-per-day cache bounds replay value anyway. The ±1-day window covers
> clock skew
> and bounds pre-mining.
>
> **Difficulty.** 20 bits is the recommended default: about 10⁶ hashes, sub-second on a phone, and a
> mass
> scope-squatter pays it per scope per day.

## 9. Anti-entropy: the client procedure [Client]

### 9.1 The heal loop

| ID          | Requirement                                                                                                                                                                                                                           |
|-------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **C-9.1-1** | On a `digest` mismatch against the local expectation for a scope, a client MUST request `list`, diff the spool's live set against local custody minus tombstoned ids, `pull` what is missing locally and `push` what the spool lacks. |
| **C-9.1-2** | The loop MUST be bidirectional.                                                                                                                                                                                                       |
| **C-9.1-3** | A client MUST refuse a `list` answer whole — never truncate it — when it names more live ids than the client's own per-scope tracking bound (§12.2) or more tombstones than the tombstone count bound (§12.2), and MAY treat it as a spool fault. |
| **C-9.1-4** | A client SHOULD bound how long it waits on a spool that accepts requests and answers none: a request timeout, and after a small number of consecutive unanswered requests, the connection itself is dropped with the ordinary reconnect backoff. |
| **C-9.1-5** | A client SHOULD NOT re-`sub` a scope the spool refused (`quota`, `pow`) on every heal round; it parks the scope for a window of its own choosing, taking the spool's `retryMs` as a hint inside that window only. |

> **Why C-9.1-3 refuses rather than truncates.** A conforming spool's live set fits its applied
> `maxFrames` and its tombstones the §12.2 count bound, while the record cap alone admits thousands of
> ids — enough to churn a client's bounded per-scope sets every round and pin its worker in pull round
> trips. A truncated view would re-anchor the client on a partial set and re-list forever; refusing the
> round costs one `list` per tick. The threshold is the client's *tracking* bound rather than its declared
> `maxFrames` because S-6.2-2 applies the most recent SUB's declaration, which a newer member may have raised.
>
> **Why bidirectional.** This is the "custody peer per scope" doing real work. A member that carried
> frames over the mesh while the spool was unreachable refills it; a fresh spool added to the config
> heals
> from any one member; members converge through the union of whatever every spool holds.

### 9.2 The outward dead-on-arrival guard

| ID          | Requirement                                                                                                                                |
|-------------|--------------------------------------------------------------------------------------------------------------------------------------------|
| **C-9.2-1** | A client MUST NOT push a frame whose cleartext-to-members `sentAt + ttlMs` (the scope's TTL, not the mesh custody TTL) has already lapsed. |

The mesh's custody store applies the same rule inward, so an expired frame neither enters local
custody
nor bounces between client and spool eviction. §6.2's guards close the loop from the spool side.

### 9.3 The invalid set

| ID          | Requirement                                                                                                                                                   |
|-------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **C-9.3-1** | A pulled blob that fails the hash check, the AEAD, the signature or the frame-set rule (§4.4) MUST enter a bounded per-spool **invalid set** keyed by blobId. |
| **C-9.3-2** | An invalid-set entry MUST never be re-pulled, never counted as held and never re-pushed.                                                                      |
| **C-9.3-3** | An invalid-set entry MAY be dropped once a `list` for its scope no longer names the id — unlisted, it can no longer be re-pulled, and holding it would only refuse a clean re-push of the same id after the garbage copy expired. |
| **C-9.3-4** | A blob the client did **not** pull — an `event` — that fails §4.4 MUST NOT enter the invalid set. It is dropped; if the spool holds it, a later `list` names it and C-9.3-1 applies. |

> **Why this is load-bearing.** Spools are untrusted storage. Without the set, one garbage blob at a
> spool
> folds into the spool's digest but never the client's: permanent divergence and infinite re-pull.
> With
> it, the divergence is accounted and inert.
>
> **Why C-9.3-4 keeps the event path out.** The set is bounded, so anything that can write into it can
> evict from it. An `event` is unsolicited: a spool that could quarantine by sending garbage events would
> push the pulled, genuine entries out oldest-first and re-open the very loop the set exists to close.
> An id nobody pulled cannot start that loop, so there is nothing for its entry to protect against.

### 9.4 The mesh bridge

| ID          | Requirement                                                                                                                                                                                                              |
|-------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **C-9.4-1** | A blob that passes §4.4 MUST re-enter delivery wrapped in a fresh mesh envelope with a full hop budget — the custody re-serve shape: same `signed`/`sig`, ttl reset, hops 0 — flowing through the ordinary inbound path. A `pqkeys` frame is delivered to the member alone (C-4.4-18). |
| **C-9.4-2** | Symmetrically, frames the member custodies for a scope, whether from the mesh or from its own sends, are sealed and pushed, and so is its own `pqkeys` wrapper where C-4.4-15 keeps one live.                          |
| **C-9.4-3** | A member MAY push a frame it does **not** custody, under the same §4.4 frame-set rule, the same C-9.2-1 guard and the same size bounds as any push — and MUST then account it per §9.6, so its own digest folds the blob it will never hold and its own heal loop never pulls it back. The receiving member sees an ordinary blob (C-9.4-1). |

Flood-dedup, idempotent persistence, roster vetting and custody capture are all unchanged. One
Internet-connected member thus bridges a whole radio island in both directions with zero new
delivery
semantics.

> **Why C-9.4-3.** A room post's delivery tick is a `relay = false` frame by design — point-to-point,
> never flooded, never custodied, because one custody row per acker on every carrier is more than a
> room's tick is worth (ADR 2026-09.aa27). When the author is reachable through the relay and nothing
> else, the tick still has a scope it belongs in; the direct push puts it there without the custody
> step, and the accounting is what keeps the pusher's digest honest about a blob it deliberately does not
> hold. `relay` is not part of the sealed record, so the author pulls it as any frame and custodies it as
> any receipt it pulls — the "no custody row" holds on the pusher (ADR 2026-09.y5f3).

### 9.5 Attachments: fetch and refill

Both working sets are derived from what the member already holds. This plane persists nothing about
attachments.

**want(scope)** is the live custodied frames that pass §4.4 for the scope and name an attachment
this
scope may carry, whose bytes are absent locally. **have(scope)** is the same set with the bytes
present.

Two frame shapes name an attachment, and where the name lives differs per type exactly as the
frame-set
rule's group id does:

| Frame type    | Field                                             | Covers                                                                                                |
|---------------|---------------------------------------------------|-------------------------------------------------------------------------------------------------------|
| `chat`        | `ChatContent.attachmentHash`                       | message images, and peer **avatars**, since a sealed `CTL_PROFILE` frame sets the same cleartext hint |
| `groupupdate` | `GroupInfo.photoHash`                             | the group's own picture; a groupupdate is already scope-eligible, so only the bytes were missing      |
| `commons`     | `CommonsPost.chat.attachmentHash`                 | a commons post's attachment (§7.4); a received post is never custodied, so a member's want for it comes from its own record of the post (C-7.4-14) |

`groupleave` names no image, and everything else fails the frame-set rule first.

| ID          | Requirement                                                                                                                                                 |
|-------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **C-9.5-1** | References MUST be deduped by hash, keeping the newest `sentAt` and the first mime seen. A frame need not name a mime at all — a `groupupdate` never does, and a `chat` frame does so only on an older sender — so a fetcher MUST tolerate its absence.                                                       |
| **C-9.5-2** | Per heal round, per (spool, scope), a client works a small bounded number of attachments at a time.                                                         |
| **C-9.5-10** | When no reference names a mime, a fetcher SHOULD take the type from its own record of the message that names the attachment, and MUST fall back to a default when it has none. The type is never needed to *fetch* — only to store and render.                                                             |

The round, per attachment:

1. `ahave` for the `aid` (§4.5). `dead` ⇒ give up on this spool for this attachment. `total = 0` ⇒
   nothing to pull, though the push half may still apply.
2. `aget` the indices the bitmap marks absent locally, in `maxAget` batches. Open each chunk, check
   its
   header against what was requested, buffer it.
3. When complete, verify `SHA-256(reassembled) = aHash` and hand the bytes to the ordinary local
   blob
   store, so screening, the message row and the UI all update exactly as they do after a radio pull.
4. Push half: `aput` the indices the bitmap marks missing at the spool, bounded by the byte budget
   and by
   §9.2's guard applied to the newest frame that references the attachment.

> **Local screening is the client's.** Step 3's store screens what it receives exactly as a radio pull's
> does, so a client that refused an image and dropped its bytes (the Android client, content filtering on)
> MAY skip steps 1–3 for that attachment rather than fetch it again only to drop it. That is local policy: it
> touches neither digest (§4.5 keeps attachments out of them) nor the push half, which needs bytes it no
> longer holds.

| ID          | Requirement                                                                                                                                                |
|-------------|------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **C-9.5-3** | A retiring scope (§3.1, §3.3) is pulled but never refilled, mirroring frames.                                                                              |
| **C-9.5-4** | Any failure — AEAD, a header that does not match the request, a final hash mismatch — MUST quarantine the `aid` per (spool, scope), extending §9.3's rule. |
| **C-9.5-11** | An attachment quarantine MAY expire after the scope's `ttlMs`, measured from when it was recorded: by then the copy that failed has left an honest spool (S-6.5-4), and presence is asked for, never listed, so no `list` can retire it the way C-9.3-3 does. |

> **Why a reference may carry no mime.** The mesh frame used to repeat the attachment's MIME beside its
> hash so a blind radio carrier could label what it custodied. That told a carrier whether a message was a
> photo or a voice note while buying nothing — custody addresses bytes by hash — so the client withdrew it
> (ADR 035) and a sealed `chat` frame now names the hash alone, converging on the shape `groupupdate` has
> always had. **Nothing at a spool changes:** §4.3 seals the whole frame, so a spool never read the field
> in the first place. A member holds the decrypted message and can simply look the type up locally, which
> is also more trustworthy than a sender's cleartext claim.
>
> **Why C-9.5-4.** The argument is identical to §9.3's: a spool is untrusted storage, and without an
> accounted invalid set a single bad chunk is re-fetched every round forever.
>
> **Partial downloads live in memory and are not persisted.** A deliberate cost: a process death
> mid-transfer re-fetches that attachment. It buys the plane's no-new-persistence property (the
> blob-id
> set is derived, never stored), and the spool-side bitmap already makes the *upload* half resume
> for
> free. Persisting them is registered in §11.
>
> **One honest bound.** The want set comes from **custody**, whose TTL (24 h on the mesh) is shorter
> than
> a scope's (48 h). A frame that has aged out of local custody stops driving an attachment fetch
> even
> though the spool may still hold the bytes. This matches the mesh's own carrier behaviour and keeps
> the
> derivation seam small. It is not a convergence problem, only a missed opportunity at the tail.

#### Deferring the push half

Attachments are the expensive object class, and a photo that crossed a radio link needs no second
copy at
a relay.

| ID          | Requirement                                                                                                                                                                          |
|-------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **C-9.5-5** | A member MAY defer the push half for an attachment while it holds positive evidence that the mesh is already carrying those bytes.                                                   |
| **C-9.5-6** | A deferral is a delay, never a refusal. It MUST re-open on its own when the evidence lapses, without waiting for new local activity, except that a member holding per-recipient proof that the recipient holds the bytes (C-9.5-8) MAY skip the push half for that attachment for good. |
| **C-9.5-7** | A deferral MUST end while the referencing frame can still drive a push, since want and have are derived from custody and an attachment stops being nameable once its frame ages out. |
| **C-9.5-8** | The evidence MUST be per-recipient, and it MUST be able to expire. A permanent signal such as a delivery ack cannot satisfy C-9.5-6 on its own. The one evidence that need not expire is **proof of bytes**: that the recipient holds the attachment's bytes, learnt over a phone-to-phone path that carries them — a short-range radio, or a direct link between the pair (`docs/DIRECT_LINKS.md`) — either the bytes reaching the recipient over one, or the recipient's own statement over one, after its hash check, that it holds them. A delivery ack, a sighting, a frame-only plane, a spool and anything in a group scope are never proof of bytes. |
| **C-9.5-9** | This option covers attachments only. Frames MUST NOT be deferred on any such signal.                                                                                                 |

> **Why C-9.5-8.** A frame can be acked while its bytes were never fetched, because an attachment
> travels
> by a separate demand-driven pull. Consequently a **group** scope cannot satisfy this rule in v1:
> its
> sealed delivery tick flips on the first receipt from *any* member, so "acked" never means "every
> member
> holds it", and deferring on it would silently strand whoever was not reached. The reference client
> therefore defers on DM scopes only, and pushes unconditionally for carried frames (not this pair's
> message at all)
> and for avatars and group photos (no message row, so no per-recipient signal exists). Proof of bytes is
> confined to DM scopes for the same reason: one member holding a photo says nothing about another.
>
> **Why C-9.5-9.** Gating frames would make the scope digest a function of local mesh state, and it
> would
> never converge again.
>
> **Reference-client policy, non-normative.** Defer while the peer was on the presence plane within
> the
> last 15 minutes **and** that message crossed a short-range radio between the two members, and stop
> 2 h before the frame leaves custody. The plane is part of the rule, not a detail of it: a receipt can
> reach the sender end-to-end across a spool, and reading delivery plane-agnostically would defer the
> upload on the strength of the very plane it feeds. A long-range, frame-only plane does not qualify
> either, since no such plane moves the bytes. Under-deferring costs relay bytes; over-deferring strands
> an image, so every uncertain case must resolve to push, including a fresh process, which has seen
> nobody yet and therefore defers nothing.
>
> The second half is read from **whichever end of the DM the member is**: the author looks for the
> recipient's receipt over a radio, and the recipient looks first at how the **bytes themselves** reached
> it and only then at the plane its copy of the message arrived on. The message's plane is a proxy, and
> the recipient sees it fail two ways: the bytes can land before the message is even stored (custody asks
> for them first), and the message can come off the spool before a slow radio delivers it while the bytes
> still cross that radio because the author deferred. A recipient that had no such reading pushed the
> photo a radio had just handed it, which is the second copy the option exists to avoid. A third party is
> unaffected: a carrier holds sealed bytes and no message of this pair at all, so it finds nothing either
> way and pushes, as do avatars and group photos.
>
> The author's half also needs a floor on **when the question can first be asked**. A client that wakes
> its worker on a local custody change evaluates this on the send itself, before any receipt could have
> come back, and a missing ack then says nothing about the radios. The reference client therefore holds
> on the sighting alone for 60 s from the frame's `sentAt`, and only for a message it authored. Both
> terms still expire on their own, so C-9.5-6 holds and the hold is seconds rather than the whole
> sighting window.
>
> A live **direct link between the pair** (`docs/DIRECT_LINKS.md`) is a sighting too, for exactly as long
> as the link is up and with no window after it: the link carries the pair's DM photos, so a photo sent
> to a recipient only a link reaches waits out the 60 s floor and the proof round below, and its
> recipient's proof over the link spares the upload. When the link idles out or closes, the next round
> pushes. A link's receipt is not a radio's: it never stands in for the second half. Radio evidence
> does, as it does beside a radio sighting: a receipt that came over a radio before it left, or bytes
> that reached the recipient, holds the photo for as long as the link stays up, up to last call.
>
> **Proof of bytes, also non-normative.** The reference client keeps a permanent record per (attachment,
> holder) that the holder has the bytes. The recipient writes itself once bytes that came off BLE, Wi-Fi
> Aware or a direct link between the pair (`docs/DIRECT_LINKS.md`) pass its hash check and are stored. The
> author writes the recipient once the recipient, asked over a live radio or direct link with the mesh's
> holder query, answers that it holds them; it answers so only for
> hash-checked bytes it would serve, and the author asks only in rounds where the peer is in sight. Either end
> of a DM that finds the record for its pair settles the attachment: no `ahave`, no `aput`, not after the peers
> part and not at last call (C-9.5-7 guards a push that is still owed, and none is). Without the record, the
> deferral above stands unchanged. The record survives a restart, so a fresh process does not upload what it
> already proved. A delivery ack never writes it: the ack says the frame arrived, and the bytes travel by a
> separate pull. The author's half rests on an unsigned answer over an unauthenticated link, a limit §10.4
> prices. Because the author asks in the same pass that might push, a pass with nothing else to defer on holds
> one proof round, at most 10 s, when the recipient is on a live radio or direct link that answers the holder
> query. A direct link carries the query only for an attachment of the pair's own conversation, which a DM
> photo always is.
> It pushes on the first pass after that only if no proof came, so the hold stays a delay (C-9.5-6).
>
> **Observability.** Nothing here is visible at a spool beyond a later `aput`, or none at all, so a
> deferring member and an eager one are the same client to the same server, and conformance is
> unaffected. It does sharpen §10's timing signal, priced there.

### 9.6 The accounted set

| ID          | Requirement                                                                                                                                                                          |
|-------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **C-9.6-1** | A pulled blob that passed §4.4 and was bridged per §9.4, but that local custody does **not** hold this blob once delivery returns (custody holds no live frame under its id, or custody's bytes or signature under the id seal to another blob), MUST enter a bounded per-(spool, scope) **accounted set** — as MUST a blob the member pushed without custodying it (C-9.4-3, C-4.4-17, C-4.4-19). The comparison is of the frame bytes themselves, never through a seal. |
| **C-9.6-2** | An accounted id MUST be folded into the client's local scope digest and counted as held, and MUST NOT be pulled again, except as C-9.6-6 allows.                                  |
| **C-9.6-3** | An accounted id MUST be dropped as soon as a `list` for its scope no longer names it, and MUST NOT be folded in while the same id is also held in custody.                        |
| **C-9.6-4** | The accounted set MUST outlive a connection. Retaining it across a process restart is permitted, not required.                                                                    |
| **C-9.6-5** | A pulled `chat` blob addressed to the member that the client's own dedup dropped, whose frame the member has never opened, matched on sender and id (no message of that sender stored under it, and no control frame of that sender's under it opened) and whose exact bytes and signature custody does not hold (it holds other bytes under the id from the same sender, or none), SHOULD be left unsettled and pulled once more after the dedup window and one heal round; a copy still dropped then is accounted per C-9.6-1. The set of such blobs MUST NOT evict: one that finds it full is accounted at once. |
| **C-9.6-6** | A blob accounted while the open of its frame had failed in a way later state on the member may cure — a DM whose sender's init the member's own replacement floor alone refused, or a frame a floored reset explains — MAY be kept apart, still folded per C-9.6-2 and never written past a restart, and SHOULD be removed from the accounted set and pulled once more at the next connected round once that state arrives (the init adopted, the floor ended), unless its frame has opened since. A blob is pulled once more at most once: one that fails again stays accounted. Such a set MUST be bounded per scope, and only a copy whose own open on that pull failed curably enters it. |

> **Why this exists.** §12.2 sets the scope TTL at 48 h against a 24 h mesh custody TTL *deliberately* —
> "longer retention stores frames the inner ratchet may no longer decrypt". That band is not an edge case,
> it is half the retention window, and every blob in it is one the client pulled, delivered and then aged
> out of custody. Without C-9.6-2 those ids sit in the spool's digest and can never enter the client's:
> the scope reports diverged for the whole second day, `list` runs on every tick, and each pull re-bridges
> a message the inner ratchet has already consumed. This is §9.3's failure exactly — "folds into the
> spool's digest but never the client's: permanent divergence and infinite re-pull" — arriving through a
> door §9.3 does not cover, because these blobs are *valid*: they fail nothing in §4.4, they die at the
> custody store's own dead-on-arrival rule, which is downstream of the bridge and reports nothing back.
>
> **Why it is not the invalid set.** §9.3's entries are "never counted as held" because a spool that
> plants garbage must not be able to move our digest. These blobs are the opposite: they are frames we
> genuinely received, and counting them as held is what the digest needs to be *true*. Keeping the two
> sets apart also keeps §9.3's quarantine counter meaning what it says — spool misbehaviour, expected 0.
>
> **Why "custody did not keep it" rather than a TTL comparison.** The client already owns one copy of the
> expiry rule, in its custody store, and that rule is convergence-critical on the mesh. A second copy in
> the spool client would be a second thing to keep in step; asking the store what it did is exact by
> construction, and it covers quota eviction and any future refusal for free.
>
> **Why C-9.6-3.** Both halves are the same divergence mirrored. An accounted id the spool has since
> expired leaves the client's fold carrying something the spool no longer counts; an id that is both
> accounted and held would XOR its own contribution out of an XOR-folded digest and cancel itself.
>
> **Why C-9.6-6.** Custody refused the frame (the 24–48 h band, or its quota), so the member's own replay after the
> adoption cannot reach it (the relay-reroot contract, rule 4), and settled for good it would open only after a restart.
> The sender re-seals nothing, since nothing crossed. One more pull per adoption or floor bounds the cost.
>
> **Why C-9.6-5.** It is a sender's re-seal of a DM (C-4.4-19) whose original the member dropped while its router kept
> the id marked: a refusal that settled rather than asked for a reset, a failure that armed no reopen, a refused reopen
> guard, or an original that reached it only as a compact radio copy custody never held. A set that evicted would let a
> contact flush real re-seals out unaccounted, so a full one accounts instead. Pulled inside the router's dedup window (ten
> minutes in the reference client) the re-seal is dropped as a duplicate, and accounted then it would never be pulled
> again and the DM would never open. One retry past the window bounds the cost at one more pull of one blob.
>
> **Why C-9.6-4.** A connection-scoped set is not a fix: a client reconnects on Doze, a network change or
> a spool restart, and each reconnect re-pulls and re-bridges the entire band. Losing the set on a process
> restart costs one such band, once, which is bounded by `maxFrames` and self-limiting — a durable set is
> therefore permitted rather than required, so the plane may stay storage-free.
>
> **Observability.** A spool sees a client that stops asking for blobs it will not take, which is what a
> converged scope looks like from the outside. Nothing new is exposed.
>
> **The reference client keeps the set across a restart** (non-normative; knit-next ADR 2026-11.p76f), for DM and pair
> scopes only, keyed by (spool, scope), and never in a backup. It leaves two kinds of id in memory only, so a restart
> still re-pulls them once: every commons blob, because a leave deletes the room's posts and a kept id would hide them
> on rejoin; a blob whose frame did not open for want of state that may still arrive (a group seed, a reset), since in
> the 24–48 h band the spool holds the only copy left; and a blob whose copy the client's own dedup dropped, which says
> nothing about whether the frame under that cleartext id was ever opened.

## 10. Security and privacy claims [Both]

### 10.1 What a spool, or whoever takes its disk, observes

- Opaque scope ids and their activity rhythm: sizes, timings, a long-lived pseudonymous channel per
  conversation era. §3's rotations bound the eras.
- Subscriber **IPs** and connection patterns. "These k IPs touch the same scope" is an edge between
  IPs
  and is the honest residual leak. **Tor removes it**, at battery and latency cost; a later
  milestone
  ships the toggle. Scope multiplexing over one WSS already blurs per-scope timing somewhat, and
  padding or cover traffic is future study (§11).
- For attachments, a **stronger size signal than frames give**: that a scope holds an object of
  roughly
  `total × 48 KiB`, when it was uploaded, and how many subscribers fetched it. Chunking quantises
  this to
  48 KiB and the keyed `aid` keeps the attachment unlinkable across scopes and unconfirmable against
  a
  candidate hash. Even so, "this conversation exchanged a ~4 MB image at 09:14" is visible in a
  way "this
  conversation exchanged some frames" is not. That is the price of carrying bytes at all, and it is
  why
  the byte quota is per scope.
- For a **pair scope** (§3.5), an id that is stable per pair rather than per session era — two
  bootstraps of the same pair, years apart, share it. Bounded by the subscription window: pending plus
  `pairGrace`, after which the scope is gone and the pair lives on its rotating DM scope.
- Across a **reset** (C-3.1-4, C-3.1-5), a timing edge between the two eras' scopes: the reset's blob lands in
  the old era's scope in the same moment, over the same connection, as the new era's scope is first
  subscribed, so a spool can link the two. It is not a new class — the C-3.1-2 drain already keeps both
  scopes subscribed from one connection for 48 h after any replacement — but it is sharper, since one blob,
  not only a subscription, marks the hand-over. And it can last longer: a member that resets again over its
  own unanswered reset keeps the same old scope and restarts its 48 h, so the old era's scope, and its link
  to each new one, stays alive for as long as the member keeps resetting. Not capped: the peer may still be
  on that root, and the reset floors (`docs/FORWARD_SECRECY_RATCHET.md` §7, §10) bound the chain.
- Where a member defers the §9.5 push half, a **proximity** signal on top of that: an upload that
  only happens once the radios stopped carrying the bytes tells a spool roughly when a conversation's
  members were apart. Where a member skips the push half for good on proof of bytes (C-9.5-8), the
  photo never goes up, which tells a spool less than a late upload does: no size and no time for that
  attachment. Its absence is a weaker hint of its own: a DM scope whose frames grow with no matching
  upload may have had its members together when they were sent. Frames stay unconditional (C-9.5-9)
  precisely so neither generalises. Both are scoped to the object class that already leaks a size and
  a time, and they buy not shipping a second copy of every photo that already crossed a radio link. A
  member that never defers gives up nothing here.
- With TURN (§7.6), that an IP asked for a credential at a given time, but not which scope it is calling
  from. **The TURN server** sees both endpoint IPs of a relayed call, its duration and its byte counts,
  never its content. **Joined**, as one operator can join them, this sharpens the IP edge above: "these k
  IPs touch the same scope" becomes "these two IPs talked for 14 minutes at 09:14". Tor cannot cover it,
  because media is UDP. With several TURN servers (C-7.6-52), each box the operator lists also sees, once per network
  change, the address of every phone that would ask for TURN there, whether it calls or not; a `host` tells the spool
  which box answered that phone fastest, which says little the phone's own address does not.
- With entitlement tickets (§7.6), a **pseudonym per holder per day**, which lets the spool link that
  holder's connections across addresses within the day, and ties each gated upload to it.
  Where one operator runs both the ticket issuer and the spool, the issuer can link each day's `ps` to an
  account, so the two joined carry one phone's scopes across the era rotations of §3 that otherwise bound
  them; only the operator's policy keeps the two apart.
- With casts (§7.7), live and never on disk: that a DM scope is in a walkie-talkie session, which side
  talks when and for how long (about two casts a second per talking side), and both subscribers' IPs.
  Padding (C-7.7-12) and a constant-bitrate encoder keep a chunk's size from saying what was said; nothing
  hides that something was. On a spool that gates casts, the ticket rule (S-7.7-6) ties the ticket
  holder's pseudonym to that timing, which the spool could already tie to the holder's subscriptions.
- With sigs (§7.8), live and never on disk: when someone in a DM or group scope is typing, about one sig every 8 s
  per typist, the subscribers' IPs, and sizes in 128-byte steps. The IPs are the ones that scope's traffic already
  shows; what is new is the timing, while a person types and before they send. The reference client's Typing
  indicators switch turns the cue off on every plane. When a contact offers a direct link, two sigs on the pair's
  DM scope, an offer and its answer, mark when the two phones tried to reach each other off the spool.
- With the commons (§7.4), the spool's HELLO is a **directory** of its rooms: whoever completes a HELLO
  learns how many rooms it runs, each one's pinned bounds and whether it takes attachments, and the names
  the operator chose to advertise. On a spool with no token that is anyone, which is why S-7.4-19 keeps names
  off such a HELLO. A tag says nothing about its room beyond staying the same for the invite's life, so a
  former member can see whether an old room still runs, which the id they hold already lets them check. The
  operator sees which rooms each connection subscribes to, as it does for any scope; with one room per spool
  that was only whether a connection was in the room.

### 10.2 What it cannot do

- Read content, rosters or delivery facts, or map a scopeId to node ids. The KDFs are keyed by
  member
  secrets, receipts are indistinguishable sealed frames, and §4.3's keyed nonce denies the
  known-plaintext confirmation oracle.
- Forge or tamper: AEAD outside, the mesh's Ed25519 frame signature inside, verified byte-exact
  after
  unsealing.
- Replay usefully: content-addressed ids, idempotent delivery, the dead-on-arrival TTL.
- Withhold *undetectably* when the scope is multi-homed: members see spool divergence via digests.
- Screen content. `moderation` (§7.5) is a request a conforming client honours, not a check the
  spool can perform or verify.

### 10.3 Compromise horizons

| Compromise                                                                                  | Reach                                                                                                                                                                                                                                                                                                                                                                                                                                              |
|---------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Content**                                                                                 | Inner v2 ratchet ciphertext with its own epoch-granularity forward secrecy. Seize-the-disk-then-compromise-a-key-later yields no message bodies beyond what the inner schemes already concede. Untouched by this layer                                                                                                                                                                                                                             |
| **Routing metadata** (the `RelayEnvelope`: ids, sender/recipient/roster, send times, types) | The scope-static outer seal (§4.2) gives it a **scope-generation** horizon. A member-device compromise plus a harvested spool disk reveals that era's envelope metadata, including frames the device itself no longer holds. A member-device compromise reveals the conversation and roster anyway, so the marginal exposure is the metadata of aged-out frames. `sealv = 2` (§11) is the reserved upgrade if that margin ever warrants epoch keys |
| **Identity file only**                                                                      | No *conversation*-scope key: every DM and group scope input is a database-tier session secret. The one identity-derived scope is the pair scope (§3.5): with the peer's public bundle it yields that scope's id and outer seal — the routing metadata of bootstrap-era frames while the scope is subscribed, never content, never a DM or group scope                                                                                             |
| **Device wipe**                                                                             | Scopes are unrecoverable (§3.1), save through a restore's anchors (C-3.1-6). Continuity is a property of live sessions and of the member's own backup, never of any server                                                                                                                                                                                                                                                                                                                                                    |
| **A member's backup file** | The identity (so every pair scope, §3.5), every group root it held (§3.2), and per DM peer one scope's id and outer seal (C-3.1-6), each valid until that pair's next reset or that group's next root: the envelopes, signal-lane cues and casts of those eras and a way to recognise the peers' subscriptions, never content, never a ratchet chain. With the identity it is also the reach of a restore: whoever restores it resets every anchored peer from a new phone |

### 10.4 Insider threats

Spam is bounded by the scope's own quotas. Key leakage is E2E's universal caveat. A departed group
member
watches old-scope ciphertext flow only until the departure re-mint rotates the id (§3.3), bounded by
the
drain window.

Scope ids and, in v1, SUB and PUSH are otherwise unauthenticated toward the spool: anyone who
*learns* a
scopeId can subscribe to its ciphertext and burn its quota. That is accepted in v1: ids are
unguessable
KDF outputs, and multi-homing plus rotation bound the damage. A TOFU scope-auth extension is
registered
in §11.

A subscriber cap (S-6.4-6) adds one harm of the same kind. Whoever learns a scopeId can fill its places
on a spool and so have that spool refuse the scope's real members `quota`. It is within what the paragraph
above accepts, since the same party can already flood the scope and burn its quota, and the same two things
bound it: the scope's other spools still serve it, and the next re-mint moves it to an id the party does
not know.

The reference client's proof of bytes (§9.5, C-9.5-8) trusts the recipient's own answer to the mesh's
holder query, which is unsigned, over a radio link whose HELLO is not authenticated. A device on a link
that claims the recipient's node id, in the author's radio range when a photo is sent, can answer that
it holds the photo and so keep it off every spool. Nothing leaks: the frame still goes up, so the
recipient knows the photo exists. But the photo has no relay copy, so it reaches the recipient only the
next time the two meet over a radio, and never if they don't. An answer over a direct link between the
pair (`docs/DIRECT_LINKS.md`) does not widen this: the link's lane is keyed from both ends' fresh secrets
inside a signal sealed on the pair's own ratchet, so only the recipient's device stands at its far end.
Closing it takes a signed answer, an additive change to the mesh wire on both ports, which this revision
does not make. The recipient's own
proof is unaffected: it is the bytes, hash-checked.

## 11. Extension register [Both]

Deliberately open, additively reachable, in no particular order.

| Extension                                  | Note                                                                                                 |
|--------------------------------------------|------------------------------------------------------------------------------------------------------|
| Cleartext `sentAt` hint on PUSH            | True-age eviction, at the cost of upload-time metadata. Revisit with soak data                       |
| UnifiedPush wake-ups                       | Per-scope random topics, to dodge endpoint linkability                                               |
| QUIC binding                               | Would define its own framing (§7.1)                                                                  |
| Storage watermark trim                     | Operator-side                                                                                        |
| Padding / cover traffic                    | Against the §10.1 timing signal                                                                      |
| Per-conversation opt-out UX                | The plane is currently global                                                                        |
| **Scope auth**                             | A TOFU `HKDF(scopeRoot, …)` credential closing the leaked-scopeId subscribe/flood hole §10.4 accepts |
| Time-based group root re-mint              | Periodic metadata-PFS and spool unlinkability, using the existing §3.2 machinery                     |
| **`sealv = 2`**                            | The epoch-keyed outer seal. The ratchet `exportEpochSeal` surfaces are reserved for it               |
| Client→spool `digest`                      | The record is direction-agnostic already                                                             |
| `CAP_SPOOL` capability bit                 | Only if client UX ever needs a peer-support signal                                                   |
| **Persisted partial attachment downloads** | §9.5 keeps them in memory, so a process death re-fetches                                             |
| Blind-signed tickets                       | Would stop a spool linking one holder's connections within a day, and an issuer linking a day's `ps` to an account (§7.6, §10.1). A later ticket `v: 2`: the client picks `ps` and the issuer blind-signs it. The public claims (`aud`, `exp`, `fl`, `ab`, `am`) need a partially blind scheme or a key per claim set |
| Ticket-gated scope creation                | `fl` bit 2 is reserved for it. The reference deployment keeps creation open (knit-spool ADR 2026-10.x9gq) |
| More signal kinds                          | Call signalling: by a revision of the signal set (C-7.8-13), as a direct link's offer and answer joined it, with no new record or HELLO key |
| Sig budgets per pseudonym or per scope     | §7.8 bounds sigs per connection, per address and spool-wide only. No ticket bit gates a sig, and no stamp is asked for one |
| Wider sig padding                          | Size buckets past 128 B, against the §10.1 size signal                                                |

## 12. Constants [Both]

### 12.1 Structural constants: these are the protocol

| Constant                        | Value                                             | Tied to                                                                                  |
|---------------------------------|---------------------------------------------------|------------------------------------------------------------------------------------------|
| record-layer version            | 1                                                 | HELLO negotiation                                                                        |
| scopeId / blobId / roots / keys | 32 B                                              | HKDF / SHA-256 native width                                                              |
| seal nonce / tag                | 12 B / 128 bit                                    | AES-256-GCM profile (§2)                                                                 |
| frame `sealv`                   | `0x01`                                            | Blob leading byte; `0x02` reserved (§11)                                                 |
| attachment `sealv`              | `0x03`                                            | §4.5                                                                                     |
| digest                          | FNV-1a-64 XOR fold, empty = 0, 8 B BE byte string | §6.3; the mesh custody digest's shape                                                    |
| `aChunkBytes`                   | 49152 (48 KiB)                                    | §4.5 — **not tunable**: it is what makes a chunk's position derivable without a manifest |
| sealed chunk size               | 49221 B (`1 + 12 + 40 + 49152 + 16`)              | §4.5 — sized to stay inside the 64 KiB `maxBlob`                                         |
| cast `sealv` / padding block    | `0x04` / 128 B                                    | §7.7                                                                                     |
| sig `sealv` / padding block     | `0x05` / 128 B                                    | §7.8                                                                                     |
| sig nonce label / aad label     | `knit/scope/v1/snonce` / `knit/scope/v1/sig`      | §7.8 — disjoint from the frame's, the chunk's and the cast's                             |
| ticket `kid` / `ps`             | 8 B / 16 B                                        | §7.6                                                                                     |
| ticket lifetime / skew          | ≤ 48 h / ±300 s                                   | §7.6 (S-7.6-14)                                                                          |
| TURN username suffix            | 10 B, 16 base32 characters                        | §7.6 (S-7.6-6, S-7.6-17)                                                                 |
| TURN servers per spool          | 1 to 4; `turnHosts` entries distinct, in server order | §7.6 (S-7.6-48) — server 1 answers an absent or unknown `host` (S-7.6-49)             |
| commons room `tag`              | 8 B, a SHA-256 prefix of the room's scope id      | §7.4 (B-7.4-16) — one-way, so its width sets only the odds of an accidental match        |

### 12.2 Defaults and suggestions: operator- or config-tunable

| Constant                                 | Value                                                   | Tied to                                                                                                                 |
|------------------------------------------|---------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------|
| default scope `ttlMs`                    | 48 h                                                    | 2× mesh custody TTL = the rotation drain window. Longer retention stores frames the inner ratchet may no longer decrypt |
| default `maxFrames`                      | 400                                                     | 2× the mesh's 200-per-sender custody bucket                                                                             |
| default `maxBlob`                        | 64 KiB                                                  | Comfortably above any mesh frame                                                                                        |
| tombstone TTL                            | = scope `ttlMs`                                         | §6.2                                                                                                                    |
| suggested tombstone count bound          | max(2 × `maxFrames`, 1024) per scope, oldest-first drop | §6.2 — caps the eviction-cycling growth vector                                                                          |
| rotation drain (old scope subscribed)    | 48 h                                                    | DM prev-root TTL mirror (§3.1, §3.3)                                                                                    |
| `mintGrace` (non-preferred minter waits) | 6 h                                                     | §3.2 — one waking day's slack before a second lineage appears                                                           |
| `maxRootVersion` / `maxRootVersionJump`  | 16 / 8                                                  | §3.2 adoption bound. The roster caps at 8, so legitimate versions never approach it                                     |
| PoW default / window                     | 20 bits / ±1 day UTC                                    | §8                                                                                                                      |
| suggested `maxScopes` / `maxPull`        | 64 / 64                                                 | HELLO-advertised, spool-tunable                                                                                         |
| max attachment / `total`                 | 8 MiB / ≤ 171 chunks                                    | The app's own attachment cap. Bounds every allocation sized by a peer-supplied `total` (C-4.5-8)                        |
| default per-scope `maxAttachBytes`       | 16 MiB                                                  | §6.5 — 2× one maximal attachment, so a scope holds a little history without becoming storage                            |
| suggested `maxAget`                      | 32                                                      | ≈1.5 MiB per batch. HELLO-advertised, spool-tunable                                                                     |
| `pairGrace`                              | 48 h                                                    | §3.5 — a pair scope outlives our own confirmation by the spool's default retention, so the answer can still be pulled |
| `restoreAnchorWindow`                    | 30 days                                                 | §3.1 C-3.1-6 — how long a restored member keeps an anchor and re-sends its reset to a peer that has not answered |
| commons `maxFrames` / `ttlMs` / `maxBlob` | 500 / 24 h / the spool's `maxBlob`, per room            | §7.4 — the daemon's `SPOOL_COMMONS_*` defaults; pinned by the operator, echoed in the `digest`                         |
| commons push budget, per room            | 20 pushes/s, burst 4×                                   | §7.4 (S-7.4-4) — a one-room spool's budget, unchanged (`SPOOL_COMMONS_RATE_PUSHES`); refused with `err rate`, never a strike |
| commons push budget, spool-wide          | 40 pushes/s over all rooms, burst 4×                    | §7.4 (S-7.4-4) — bounds the commons' egress, the sum over rooms of rate × members; binds only once two rooms are busy; refused with `err rate`, never a strike |
| commons deferral bound                   | 8 rounds                                                | §7.4 — how long a post waits for its author's profile before it is quarantined                                        |
| `maxPairScopes`                          | 8                                                       | §3.5 — headroom under `maxScopes`                                                                                       |
| suggested invalid / accounted set bound  | 512 ids per (spool, scope), oldest-first drop           | §9.3, §9.6 — above a full scope (`maxFrames` = 400), so eviction is the pathological case, not the ordinary one; also the C-9.1-3 listing threshold, so a listing never exceeds what the sets can hold |
| suggested silent-request strike count    | 3 consecutive, at a 30 s request timeout                | §9.1 (C-9.1-4) — the reference client                                                                                  |
| suggested refused-scope park             | 5 min floor, 1 h cap                                    | §9.1 (C-9.1-5) — `retryMs` honoured inside that window only                                                            |
| intro re-send / answer floors            | 20 h / 1 h                                              | §3.5 client policy: re-send an unconfirmed intro under the 24 h custody TTL; answer an init-bearing peer at most hourly |
| TURN credential lifetime                 | 5 min, at most 1 h                                      | §7.6 (S-7.6-8) — bounds when a credential can start relaying, not a call's length                                      |
| suggested `turnreq` rate                 | 4 per connection per 10 min, burst 2                    | §7.6 (S-7.6-5) — and per IP                                                                                             |
| TURN server probe                        | 3 STUN Bindings per entry, 200 ms apart, 1 s timeout     | §7.6 (C-7.6-52) — on a network change or a new entry only; the score is the least round trip                           |
| TURN ranking tie / refusal demotion      | 10 ms / 5 min                                           | §7.6 (C-7.6-51, C-7.6-53, C-7.6-54) — ties keep the spool's order; a refused server goes last                           |
| default ticket upload budget             | 32 MiB per pseudonym per day                            | §7.6 (S-7.6-22) — the reference daemon's; a ticket's `ab` may lower it                                                  |
| ticket `am`                              | absent: the spool's own per-attachment limit            | §7.6 (S-7.6-31) — rounded down to whole `aChunkBytes`; it can only lower a limit                                        |
| spool names                              | one; a second only while it is renamed                  | §7.6 (S-7.6-47) — a holder with tickets for both counts twice in every bound kept per pseudonym                         |
| casts                                    | off by default; suggested `rate` 4/s, burst 4×; `maxBytes` 2048; spool-wide 200/s, burst 4× | §7.7                                                                     |
| sigs                                     | on by default; `rate` 2/s, burst 4×; `maxBytes` 8192; per address 8 × `rate` (16/s, burst 64); spool-wide 200/s, burst 4× | §7.8 — the daemon's `SPOOL_RATE_SIGS`, `SPOOL_MAX_SIG`, `SPOOL_RATE_SIGS_TOTAL`; `rate` 0 leaves `sig` out of HELLO |

## 13. Test vectors [Both]

Pinned verbatim by `ScopeVectorTest` and `SpoolRecordsTest`; regenerate only with an intended scheme
change, updating both together. Byte-array fixtures follow
`fixture(n, seed)[i] = (7·i + seed) mod 256`;
all values lowercase hex.

Inputs:

```
nodeIdA      = "aaaaabbbbbcccccdddddeeeeef"          nodeIdB = "zzzzzyyyyyxxxxxwwwwwvvvvvu"
groupId      = "g-00112233445566778899aabb"
pairwiseRoot = fixture(32, 1)  = 01080f161d242b323940474e555c636a71787f868d949ba2a9b0b7bec5ccd3da
groupRoot    = fixture(32, 2)  = 020910171e252c333a41484f565d646b727980878e959ca3aab1b8bfc6cdd4db
sig          = fixture(64, 4)  = 040b121920272e353c434a51585f666d747b828990979ea5acb3bac1c8cfd6dd
                                 e4ebf2f900070e151c232a31383f464d545b626970777e858c939aa1a8afb6bd
signed       = fixture(40, 5)  = 050c131a21282f363d444b525960676e757c838a91989fa6adb4bbc2c9d0d7de
                                 e5ecf3fa01080f16
```

Derivations (§3):

```
dmScopeId       = aeced0ad65f9e416c3a4d6015ff6bd61849df5bcaf89b5a6f19aa9d654e7a8b2
dmSealKey       = fe7c47b82425bb4dbbd224ca192bf81131bdae07299380728b6eb3721d82eac7
dmNonceKey      = 1704dfd72d5f529e8491784d17ed69e10fa7cbc2236667c23c77638dfd645dbe
groupScopeId v1 = c5c544c7c4cb09c72557075ea90adc26b9b8bfa2676d227ef41a581f8c30f53d
groupScopeId v2 = 8ea040bce4597fb6d08dabd50ddc2342fb79775134f7b81de97125847589fef1   // rotation pin
groupSealKey v1 = b7a89432dc831b4035b8bb4709932e696cfe635b26ace09b448b4c600748eb4d
groupNonceKey v1= a35ac015c70ba45bdbb88b23d48d7ea60933fd311605daf7f75f1540c15f28ce
```

Pair scope (§3.5; appended 2026-08-25 — the rows above did not move). `IK_A` is the X25519 scalar
`fixture(32, 3)`, `IK_B` the scalar `fixture(32, 8)`; the secret is `X25519(IK_A, pub(IK_B))`, and the
context is the DM context of `nodeIdA`/`nodeIdB`:

```
pairSecret      = 536a5e63f420ed78cd6166913a87d57562938cc18d2992f443ded7e7eca0f744
pairScopeId     = bf46c96f08e53c8db14c1343c3fac9e5863732addae8baa0de2cf7681ca26855
pairSealKey     = a9fc082b054b4e903b304143996471960eb3cd3b075e6537e2dc556f4856de95
pairNonceKey    = e560060de754aa7d3759188568cbbb1cc2a7eccdeba81bfb9bdd68bc35b81285
```

Commons (§7.4; appended 2026-09-12 — the rows above did not move). The invite secret is `fixture(32, 10)`;
the invite string is what `knit-spool commons-invite` prints for it:

```
commonsSecret   = 0a11181f262d343b424950575e656c737a81888f969da4abb2b9c0c7ced5dce3
commonsInvite   = knit-commons:v1:ChEYHyYtNDtCSVBXXmVsc3qBiI-WnaSrsrnAx87V3OM
commonsScopeId  = a081eddb259895d4b9e26b3142e5ce0d88e08721aed57f9ead6e6eb99b10edd6
commonsSealKey  = 31fb89763fc57db88b263cc05b47c6546a3aab33e32cd72dcb0a28bf90400c62
commonsNonceKey = b932a11365737c35238425655e86f3febbc6fe77e1189cb9f13e8a14e565877d
```

Commons rooms (§7.4; appended 2026-10-24 — the rows above did not move). The tag of the room above; a second
room whose secret is `fixture(32, 11)`; and a HELLO running both, minimal like `helloSpoolCommonsAttach`
(`t`, `v`, then `commons` and `rooms` in that order): the first room `name = "Home"` with the bounds of
`helloSpoolCommons`, the second with no name, `maxFrames = 200`, the same `ttlMs` and `maxBlob`, and
`attach = true`. The reference client pins them (`ScopeVectorTest`, `SpoolRecordsTest`); `knit-spool` picks them up
with its half (Appendix A):

```
commonsTag      = b15333db903e9745
commonsSecret2  = 0b121920272e353c434a51585f666d747b828990979ea5acb3bac1c8cfd6dde4
commonsScopeId2 = ae34feaf814400c10160a8351729da34ee3c4b48ab69ecfca5eb9d168bf2c29e
commonsTag2     = a2f73b72abeabcb1
helloSpoolRooms = a461746568656c6c6f61760167636f6d6d6f6e73a4646e616d6564486f6d65696d61784672616d65731901
                  f46574746c4d731a05265c00676d6178426c6f621a0001000065726f6f6d7382a56374616748b15333db
                  903e9745646e616d6564486f6d65696d61784672616d65731901f46574746c4d731a05265c00676d6178
                  426c6f621a00010000a56374616748a2f73b72abeabcb1696d61784672616d657318c86574746c4d731a
                  05265c00676d6178426c6f621a0001000066617474616368f5
```

Seal (§4; keys and scopeId are the DM values above; deterministic, so sealing twice is
byte-identical):

```
blob   = 01e6844e8145bbc9581e53f9b0c4019dba5968bb7216685432e7412e1e9a56c8136af0829fdea4c8613b18b7
         df038f08613fa34fd474f93da53da1a05c0350bf9b681290b880083a5593839b08b2496f79d7ddcaefc40943
         d1c0757ce594a12326d551e07a62528d62744ef30b9b24bea8a58856a6545436d099519a1706e1308b3ffe432e
blobId = 8e5c2b6d8be66bb1204b644ebcc62f923bb27b659ecffb9344d35f7eb930d9c2
```

Attachment seal (§4.5; same DM keys and scopeId; `aHash = fixture(32, 6)`, a **one-chunk**
attachment —
`total = 1` makes chunk 0 the final chunk, the one that may be short, so the vector stays quotable
instead of carrying 48 KiB):

```
aHash  = fixture(32, 6)  = 060d141b222930373e454c535a61686f767d848b9299a0a7aeb5bcc3cad1d8df
chunk0 = fixture(48, 7)  = 070e151c232a31383f464d545b626970777e858c939aa1a8afb6bdc4cbd2d9e0
                           e7eef5fc030a11181f262d343b424950
aid    = 4bb7dde9341d80ff87ea9f6709699f68f859ff9268fac97aa809e0f8c8d48bb1
achunk = 036f83df42c1392e66eb87ae260f86d05080e007e9d59c6502eca05fd814664927416d29899375df3405d156
         4e7122a16eb5a095169dfa56d078b24fcae72a6c2c1089f75ffdd9c427706abc7dba44a5cb2847c95128a2c1
         d5360cb13980a80f2800bd718b7686b39cce91674728902979241dd815
cid    = e21f04fd3f95cade1a9a7424f6ab9bb45a9e185c836524c9ae7920a8fdfe0c27
```

Digest (§6.3):

```
digest(∅) = 0000000000000000
digest({fixture(32,11), fixture(32,12), fixture(32,13)}) = 834b13d8dc060ce5
```

PoW (§8):

```
scopeId = fixture(32, 9) = 0910171e252c333a41484f565d646b727980878e959ca3aab1b8bfc6cdd4dbe2
day = 20680, powBits = 8  →  smallest n = 8
SHA-256(input) = 00b776b91276563998bb57f8f3f73a05e0d8afcd3dce8a2583d6d466aadb620e
```

Records (§7; whole-record CBOR, field values as in `SpoolRecordsTest`):

```
helloSpool   = a561746568656c6c6f617601636d696e01666c696d697473a6676d6178426c6f621a00010000696d6178
               5265636f72641a00020000696d617853636f7065731840676d617850756c6c18406c6d61784672616d65
               734361701903e8686d617854746c4d731a240c840067706f774269747314
helloClient  = a261746568656c6c6f617601
sub          = a3617463737562617101647375627381a36573636f7065582001080f161d242b323940474e555c636a71
               787f868d949ba2a9b0b7bec5ccd3da66626f756e6473a3696d61784672616d65731901906574746c4d73
               1a0a4cb800676d6178426c6f621a0001000063706f77a2616e182a61641950c8
digest       = a66174666469676573746573636f7065582001080f161d242b323940474e555c636a71787f868d949ba2
               a9b0b7bec5ccd3da6664696765737448020910171e252c3365636f756e74036466756c6cf466626f756e
               6473a3696d61784672616d65731901906574746c4d731a0a4cb800676d6178426c6f621a00010000
listRequest  = a36174646c6973746171026573636f7065582001080f161d242b323940474e555c636a71787f868d949b
               a2a9b0b7bec5ccd3da
listResponse = a56174646c6973746171026573636f7065582001080f161d242b323940474e555c636a71787f868d949b
               a2a9b0b7bec5ccd3da67626c6f62496473825820030a11181f262d343b424950575e656c737a81888f96
               9da4abb2b9c0c7ced5dc5820040b121920272e353c434a51585f666d747b828990979ea5acb3bac1c8cf
               d6dd6a746f6d6273746f6e6573815820050c131a21282f363d444b525960676e757c838a91989fa6adb4
               bbc2c9d0d7de
pull         = a461746470756c6c6171036573636f7065582001080f161d242b323940474e555c636a71787f868d949b
               a2a9b0b7bec5ccd3da67626c6f62496473815820030a11181f262d343b424950575e656c737a81888f96
               9da4abb2b9c0c7ced5dc
blob         = a4617464626c6f626573636f7065582001080f161d242b323940474e555c636a71787f868d949ba2a9b0
               b7bec5ccd3da66626c6f6249645820030a11181f262d343b424950575e656c737a81888f969da4abb2b9
               c0c7ced5dc64646174615830060d141b222930373e454c535a61686f767d848b9299a0a7aeb5bcc3cad1
               d8dfe6edf4fb020910171e252c333a41484f
push         = a6617464707573686171046573636f7065582001080f161d242b323940474e555c636a71787f868d949b
               a2a9b0b7bec5ccd3da66626c6f6249645820030a11181f262d343b424950575e656c737a81888f969da4
               abb2b9c0c7ced5dc64646174615830060d141b222930373e454c535a61686f767d848b9299a0a7aeb5bc
               c3cad1d8dfe6edf4fb020910171e252c333a41484f63706f77a2616e182a61641950c8
event        = a46174656576656e746573636f7065582001080f161d242b323940474e555c636a71787f868d949ba2a9
               b0b7bec5ccd3da66626c6f6249645820030a11181f262d343b424950575e656c737a81888f969da4abb2
               b9c0c7ced5dc64646174615830060d141b222930373e454c535a61686f767d848b9299a0a7aeb5bcc3ca
               d1d8dfe6edf4fb020910171e252c333a41484f
okBare       = a26174626f6b617103
okMissing    = a36174626f6b617103676d697373696e67815820040b121920272e353c434a51585f666d747b82899097
               9ea5acb3bac1c8cfd6dd
errScoped    = a461746365727264636f64656a746f6d6273746f6e65646171046573636f7065582001080f161d242b32
               3940474e555c636a71787f868d949ba2a9b0b7bec5ccd3da
errRate      = a461746365727264636f64656472617465636d736769736c6f7720646f776e6772657472794d73197530
```

Attachment records (§7.3; `aid = fixture(32, 7)`, `cid = fixture(32, 8)`, `data = fixture(48, 6)`):

```
helloSpoolAttach = a561746568656c6c6f617601636d696e01666c696d697473a9676d6178426c6f621a00010000696d
                   61785265636f72641a00020000696d617853636f7065731840676d617850756c6c18406c6d617846
                   72616d65734361701903e8686d617854746c4d731a240c84006e6d61784174746163684279746573
                   1a01000000696d6178414368756e6b19c045676d617841676574182067706f774269747314
helloSpoolCommons = a661746568656c6c6f617601636d696e01666c696d697473a6676d6178426c6f621a00010000696d
                    61785265636f72641a00020000696d617853636f7065731840676d617850756c6c18406c6d617846
                    72616d65734361701903e8686d617854746c4d731a240c840067706f77426974731467636f6d6d6f
                    6e73a4646e616d6564486f6d65696d61784672616d65731901f46574746c4d731a05265c00676d6178
                    426c6f621a00010000
helloSpoolCommonsAttach = a361746568656c6c6f61760167636f6d6d6f6e73a4696d61784672616d65731901f46574746c4d73
                    1a05265c00676d6178426c6f621a0001000066617474616368f5
helloSpoolModeration = a661746568656c6c6f617601636d696e01666c696d697473a6676d6178426c6f621a00010000696d
                    61785265636f72641a00020000696d617853636f7065731840676d617850756c6c18406c6d617846
                    72616d65734361701903e8686d617854746c4d731a240c840067706f7742697473146a6d6f646572
                    6174696f6ef5
ahave            = a461746561686176656171056573636f7065582001080f161d242b323940474e555c636a71787f86
                   8d949ba2a9b0b7bec5ccd3da636169645820070e151c232a31383f464d545b626970777e858c939a
                   a1a8afb6bdc4cbd2d9e0
ahas             = a6617464616861736171056573636f7065582001080f161d242b323940474e555c636a71787f868d
                   949ba2a9b0b7bec5ccd3da636169645820070e151c232a31383f464d545b626970777e858c939aa1
                   a8afb6bdc4cbd2d9e065746f74616c0364626974734109
ahasDead         = a7617464616861736171056573636f7065582001080f161d242b323940474e555c636a71787f868d
                   949ba2a9b0b7bec5ccd3da636169645820070e151c232a31383f464d545b626970777e858c939aa1
                   a8afb6bdc4cbd2d9e065746f74616c006462697473406464656164f5
aget             = a6617464616765746171066573636f7065582001080f161d242b323940474e555c636a71787f868d
                   949ba2a9b0b7bec5ccd3da636169645820070e151c232a31383f464d545b626970777e858c939aa1
                   a8afb6bdc4cbd2d9e06466726f6d00616e02
achunk           = a7617466616368756e6b6573636f7065582001080f161d242b323940474e555c636a71787f868d94
                   9ba2a9b0b7bec5ccd3da636169645820070e151c232a31383f464d545b626970777e858c939aa1a8
                   afb6bdc4cbd2d9e0636964780165746f74616c03636369645820080f161d242b323940474e555c63
                   6a71787f868d949ba2a9b0b7bec5ccd3dae164646174615830060d141b222930373e454c535a6168
                   6f767d848b9299a0a7aeb5bcc3cad1d8dfe6edf4fb020910171e252c333a41484f
aput             = a9617464617075746171076573636f7065582001080f161d242b323940474e555c636a71787f868d
                   949ba2a9b0b7bec5ccd3da636169645820070e151c232a31383f464d545b626970777e858c939aa1
                   a8afb6bdc4cbd2d9e0636964780165746f74616c03636369645820080f161d242b323940474e555c
                   636a71787f868d949ba2a9b0b7bec5ccd3dae164646174615830060d141b222930373e454c535a61
                   686f767d848b9299a0a7aeb5bcc3cad1d8dfe6edf4fb020910171e252c333a41484f63706f77a261
                   6e182a61641950c8
```

TURN credentials (§7.6; `turnSecret = "knit-turn-test-secret"`, `exp = 1800000000`, suffix bytes
`fixture(10, 11)`, and a `turncred` with `q = 7` and the URLs
`turn:spool.example:3478?transport=udp`, `turns:spool.example:5349?transport=tcp`):

```
user           = 1800000000:bmjbsibhfy2tyq2k
pass           = yV18C+LcL6biIfL7ZVOuV9xVuoU=
helloSpoolTurn = a661746568656c6c6f617601636d696e01666c696d697473a6676d6178426c6f621a00010000696d
                 61785265636f72641a00020000696d617853636f7065731840676d617850756c6c18406c6d617846
                 72616d65734361701903e8686d617854746c4d731a240c840067706f774269747314647475726ef5
turnreq        = a26174677475726e726571617107
turncred       = a66174687475726e637265646171076475726c738278257475726e3a73706f6f6c2e6578616d706c
                 653a333437383f7472616e73706f72743d75647078267475726e733a73706f6f6c2e6578616d706c
                 653a353334393f7472616e73706f72743d7463706475736572781b313830303030303030303a626d
                 6a6273696268667932747971326b6470617373781c79563138432b4c634c36626949664c375a564f
                 7556397856756f553d636578701a6b49d200
```

Several TURN servers (§7.6; S-7.6-48, S-7.6-49): `helloSpoolTurn`'s map with
`turnHosts = ["spool.example:3478", "[2001:db8::7]:3478"]` as its seventh key, and a `turnreq` with `q = 7` naming
the second, in the key order `t`, `q`, `host`. Copied from knit-spool `feat/nearest-turn` @ `ee3497b`
(`TurnRecordVectorTest`, knit-spool ADR 2026-10.u5f4), where a hand-built CBOR encoder made them, independently of
either codec:

```
helloSpoolTurnHosts = a761746568656c6c6f617601636d696e01666c696d697473a6676d6178426c6f621a00010000696d
                      61785265636f72641a00020000696d617853636f7065731840676d617850756c6c18406c6d617846
                      72616d65734361701903e8686d617854746c4d731a240c840067706f774269747314647475726ef5
                      697475726e486f737473827273706f6f6c2e6578616d706c653a33343738725b323030313a646238
                      3a3a375d3a33343738
turnreqHost         = a36174677475726e72657161710764686f7374725b323030313a6462383a3a375d3a33343738
```

Entitlement tickets (§7.6). The key pair is RFC 8032 §7.1 TEST 1, so the public half comes from the RFC;
`aud = "lab.example"`, `nbf = 1800000000`, `exp = 1800086400`, `ps = 00 01 … 0f`, `fl = 1`, and the `ent` record with `q = 7`. Then the same fixture with `fl = 3` and
`ab = 134217728`; a HELLO with `ent` and `entGates = 11`; one with `ent` and
`stun = ["stun:lab.example:3478"]`; and the fixture with `fl = 2`, `ab = 1310720` and `am = 262144` (S-7.6-31, nine
keys, `am` last), copied from knit-spool `feat/free-tickets` @ `061bad2` (`TicketVectorTest`, knit-spool ADR
2026-10.h4ps):

```
seed          = 9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60
public        = d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a
kid           = 21fe31dfa154a261
tk            = a7617601636b69644821fe31dfa154a261636175646b6c61622e6578616d706c65636e62661a6b49d200
                636578701a6b4b238062707350000102030405060708090a0b0c0d0e0f62666c01
sig           = c0740d14d5f46f2771721c593fa34a6e926b39182955cc6f8fb15365dddcf229
                da2cb33bdf6f23881cf4b153eedc4238e143fa53ef1a834961040bb55818b809
ent           = a4617463656e7461710762746b584ba7617601636b69644821fe31dfa154a261636175646b6c61622e
                6578616d706c65636e62661a6b49d200636578701a6b4b238062707350000102030405060708090a0b
                0c0d0e0f62666c01637369675840c0740d14d5f46f2771721c593fa34a6e926b39182955cc6f8fb153
                65dddcf229da2cb33bdf6f23881cf4b153eedc4238e143fa53ef1a834961040bb55818b809
tkFiles       = a8617601636b69644821fe31dfa154a261636175646b6c61622e6578616d706c65636e62661a6b49d200
                636578701a6b4b238062707350000102030405060708090a0b0c0d0e0f62666c036261621a08000000
sigFiles      = 1942b4b07f1ef10f7e4061e822d909876b2e5a1597469c5aa70c87c5909dbc9c
                c24dc7703dfcb8a33ea190b19e4b9a9f460319f9ec2d11d17e787afe551b5d0a
helloEntGates = a461746568656c6c6f61760163656e74f568656e7447617465730b
helloEntStun  = a461746568656c6c6f61760163656e74f5647374756e81757374756e3a6c61622e6578616d706c653a
                33343738
tkFilesAm     = a9617601636b69644821fe31dfa154a261636175646b6c61622e6578616d706c65636e62661a6b49d200
                636578701a6b4b238062707350000102030405060708090a0b0c0d0e0f62666c026261621a0014000062
                616d1a00040000
sigFilesAm    = 6ca646d923b0d93996c771aed64d590d8fc515214eb04ec01cbc7ad838863e45
                c60d831eaa035258542758592712cd7a33e23f7969884f6ae9585053275bc000
```

Casts (§7.7): one record for both directions, with `scope = 00 01 … 1f` and `data = a0 a1 … af`; a HELLO
with `ent` and `cast = {2048, 4}`; and the ticket fixture with `fl = 9` (TURN and cast). Then the seal on
the DM fixture above (`dmSealKey`, `dmNonceKey`, `dmScopeId`), with the `sig` and `signed` inputs above
(64 and 40 bytes):

```
cast      = a3617464636173746573636f70655820000102030405060708090a0b0c0d0e0f101112131415161718191a
            1b1c1d1e1f646461746150a0a1a2a3a4a5a6a7a8a9aaabacadaeaf
helloCast = a461746568656c6c6f61760163656e74f56463617374a2686d61784279746573190800647261746504
tkCast    = a7617601636b69644821fe31dfa154a261636175646b6c61622e6578616d706c65636e62661a6b49d200
            636578701a6b4b238062707350000102030405060708090a0b0c0d0e0f62666c09
sigCast   = 9f0d82c5e15ddc486fc693a848dd2e937df32e505f22631dde6a49f82435d147
            b64da30b5ac432ef18ee9e2349c4c8915cc8e9d5a3e829f95c2784bc5a5f530f
castSeal  = 0486dfeaff6b30c3cebc549d35183a43023f9b0c354d6f49d5cc1bac81def2774409f7f4ef746f0f4491271f
            09f7d2635d2534931edda7a37adf7b73bd7c0e4a7a08e381a0861afaa8d7bd57436bf0bf26a80fd14a99a9ae
            adc356cc58a785ee926ca293e1632be7c7da48dbbb51a7949e6743e392774d9f469d69cdd86b02f9c71f9141
            5ca1b114fe8db955ad94fa4679cffb59ade46563a3650fd4b3
```

Signals (§7.8): `helloSpool` with `sig = {8192, 2}` as its sixth key; a c→s `sig` on the cast record's fixture
(`scope = 00 01 … 1f`, `data = a0 a1 … af`); then a DM typing cue from `nodeIdA` to `nodeIdB`, with frame id
`Bg0UGyIpMDc-RUxTWmFobw` (`fixture(16, 6)` in base64url), `sentAt = 1800000000000` and an empty `TypingContent`, and
its sig seal on the DM fixture above with the `sig` input above (64 bytes):

```
helloSpoolSig = a661746568656c6c6f617601636d696e01666c696d697473a6676d6178426c6f621a0001
                0000696d61785265636f72641a00020000696d617853636f7065731840676d617850756c
                6c18406c6d61784672616d65734361701903e8686d617854746c4d731a240c840067706f
                77426974731463736967a2686d61784279746573192000647261746502
sigRecord     = a36174637369676573636f70655820000102030405060708090a0b0c0d0e0f1011121314
                15161718191a1b1c1d1e1f646461746150a0a1a2a3a4a5a6a7a8a9aaabacadaeaf
sigTyping     = a6647479706566747970696e676269647642673055477949704d44632d52557854576d46
                6f62776873656e6465724964781a61616161616262626262636363636364646464646565
                656565666673656e7441741b000001a3185c50006b726563697069656e744964781a7a7a
                7a7a7a797979797978787878787777777777767676767675677061796c6f616441a0
sigSeal       = 0589ed1b8a7ebe6aae19a950ae72daccbf1068d2def69efb14b5d37f246d8b0d44f21aef
                6965c55c8bf204ae5d90ab0e12f2eaba379f50f2b978efa6bd68f40315464aafabdfaea1
                e815b52a4f3ef14e52a76b0f044273057be1572b7faafc5fe42ca4399bab727eccc8a47b
                1ee6918e94d72baf36910165ac1d3be2f76864a8a0dcc3bcd36057222f6d1b3cc7c0a8f4
                8b2789206d1cff1c457643415753130ae325aabbf994f98b32b6ff09eda346df7b0950fc
                dd55fa0c17503272e5551c970146f1ded14b8872c2154c9fdf68d65c6facd8278f4f5ad2
                95edd6d10c817be7c652a1542f0092eaa1b846e9915d6f0730756d330f9bdac6d506145a
                ab02e2452fda630b9f57f4d338d00a120029ded1e59f915544f72827aee86e1cc8
```

The §7.6 to §7.8 vectors are pinned by knit-spool's `TurnRecordVectorTest`, `TicketVectorTest`,
`CastRecordVectorTest` and `SigRecordVectorTest`, `castSeal` by the reference client's cast seal tests, and
`sigTyping` and `sigSeal` by its `ScopeVectorTest`, which `SpoolRecordsTest` joins for `helloSpoolSig` and `sigRecord`. The reference client pins the TURN
records, `helloSpoolTurnHosts` and `turnreqHost` among them, in `SpoolTurnRecordsTest`, and the ticket records in
`SpoolTicketRecordsTest`.

## Appendix A. Implementation status

Non-normative. What the spec describes that runs today, and what is specified but not yet on the
wire.

| Section                                         | Status                                                                                                                                     | Where                                                            |
|-------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------|
| §2 encodings, §6.3 digest                       | Shipped both sides                                                                                                                         | `ScopeCrypto`, `SpoolCodec`, `knit-spool`                        |
| §3.1 DM scopes                                  | Shipped, C-3.1-4/5 included (2026-10-16); C-3.1-6 implemented in the reference client, not yet released (#324)                                                        | `ScopeCrypto`, `ScopeRegistry`, `RatchetSessions.exportedRoots`  |
| §3.2 group root, §3.3 group scopes              | Shipped                                                                                                                                    | `GroupRootPolicy`, `GroupRootStore`, `GroupKeyPayload.gr`, DB v3 |
| §3.5 pair scopes                                | Shipped                                                                                                                                    | `ScopeCrypto.pairSecret`, `ScopeRegistry.pairs`, `IntroSync`      |
| §7.4 the commons                                | Shipped both sides for one room per spool; posts, reply quotes, reactions and keyed attachments (where the spool advertises `attach`); hidden in the reference client's release builds. Several rooms per spool (`rooms`, the tag, the two push budgets, C-7.4-17/18; 2026-10-24): client half built in the reference client, spool half in `knit-spool` 0.6.0. Rooms changed without a restart (S-7.4-21; 2026-10-25): spool half in `knit-spool` to follow; clients need nothing new | `ScopeCrypto.commons*`, `CommonsAdverts`, `CommonsInvite`, `ScopeSync`, `knit-spool` |
| §7.6 TURN credentials, tickets, STUN            | Shipped both sides: off on a spool until its operator configures it, and the reference client calls through it since 2.10.0. Several TURN servers per spool (`turnHosts`, `host`, C-7.6-51 to C-7.6-54; 2026-10-25): client half built in the reference client, spool half in `knit-spool` to follow its release | `ScopeSync`, `SpoolConnection`, `call/`, `knit-spool`            |
| §7.8 signals                                    | Spool side built in `knit-spool` 0.8.0-dev.2, on by default; client half built in the reference client for typing cues, not yet in a shipped build | `ScopeSync`, `SpoolConnection`, `ScopeFrames`, `knit-spool`     |
| §7.7 casts                                      | Spool side built in `knit-spool` (experimental, off by default); client half in development, not in a shipped build                     | `knit-spool`                                                     |
| §7.5 send-side moderation                       | Spool side shipped (`SPOOL_REQUIRE_MODERATION`); client half not yet implemented — a current client tolerates the field and ignores it (B-2-2) | `knit-spool`                                                     |
| §4.1–§4.4 sealing and frame rules               | Shipped                                                                                                                                    | `ScopeCrypto`, `ScopeFrames`                                     |
| §4.5 attachments                                | Shipped                                                                                                                                    | `ScopeCrypto.sealChunk`, `ScopeAttachments`                      |
| §4.4 `pqkeys` (C-4.4-15 to C-4.4-18)           | Client half built in the reference client, not in a shipped build; the iOS port in development (ADR 2026-11.d97g)                           | `ScopeFrames`, `ScopeSync`, `SpoolPqKeys`                        |
| §4.4 re-seals (C-4.4-19), §9.6 C-9.6-5         | Client half built in the reference client, not in a shipped build; the iOS port mirrors the outcome (the relay-reroot contract §3)         | `ScopeSync`, `ResealHold`, `MeshManager.reseal`                  |
| §5 scope config ctl, §5.1 homes                 | **On the wire, applied and issued; nothing moves yet.** `ctl = 7` is stored last-writer-wins per issuer, issued by the home rules of §5.1, and places each scope at its relays; every home is `public-1` and the directory read is off, so no config is sent today. Bounds stay §12 defaults | `ScopeConfigPolicy`, `ScopeConfigRepository`, `ScopeSpools`, `ScopeConfigIssuer`, `HomeStore`, `PublicSpools` |
| §6 spool behaviour                              | Shipped                                                                                                                                    | `knit-spool` + conformance suite                                 |
| §7 record layer, §7.3 attachment records        | Shipped both sides                                                                                                                         | `SpoolRecords`, `SpoolConnection`, `knit-spool`                  |
| §8 proof of work                                | Shipped both sides                                                                                                                         | `SpoolPow`                                                       |
| §9.1–§9.4 heal loop, guard, invalid set, bridge | Shipped                                                                                                                                    | `ScopeSync`                                                      |
| §9.6 accounted set                              | Shipped, kept across a restart for DM and pair scopes; a commons, and a frame that may open later, re-pull once (ADR 2026-11.p76f)         | `ScopeSync`                                                      |
| §9.4 C-9.4-3 direct push                        | Shipped — one frame class today, a room post's `relay = false` delivery tick at its ride deadline (ADR 2026-09.y5f3)                        | `ScopeSync.pushDirect`                                           |
| §9.5 attachment fetch and refill                | Shipped, minus persisted partial downloads (§11)                                                                                           | `ScopeSync`, `ScopeAttachments`                                  |
| §9.5 push-half deferral                         | Shipped, DM scopes only; a DM photo its recipient provably holds is never pushed (C-9.5-8's proof of bytes, ADR 2026-10.vy27)              | `AttachmentDeferPolicy`, `AttachmentHolderDao`                   |
| §10 Tor for the IP edge                         | Deferred                                                                                                                                   | §11                                                              |

The plane is **off by default** and gated behind a one-time consent disclosure. With it off, or with
no
spool configured, the client opens no socket at all. It is **reachable** in shipped builds from the
reference client's 2.4.0 (ADR 064) — 2.3.0 and 2.3.1 carried this implementation but hid every way into
it behind a build flag. Neither the wire nor any derivation differs between the two states.

## Appendix B. Change log

Non-normative. Wire compatibility is stated per entry: no entry has changed a spool record, a
derivation,
or a §13 vector. Two entries touch a *mesh* frame payload rather than this plane — 2026-08-19 adds a
field, 2026-08-23 stops populating one — both additively and without moving an existing golden vector;
the plane itself was unaffected either time, since a spool never decodes a frame.

| Date       | Change                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          | Asks of implementers                                                                                                                                                                               |
|------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| 2026-08-15 | v1 draft published with ADR 019                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 | —                                                                                                                                                                                                  |
| 2026-08-16 | Eight ambiguities the daemon build surfaced, resolved as semantic clarifications (§6.2, §6.4, §7.1, §7.2, §12)                                                                                                                                                                                                                                                                                                                                                                                                  | None                                                                                                                                                                                               |
| 2026-08-16 | **Group scopes (M4).** §3.2's v1 mint opened from the creator to any member, with preferred-minter-plus-grace damping, which also unfreezes a departure re-mint whose re-minter never comes back. Adoption gained two mandatory insider-DoS bounds (C-3.2-10, C-3.2-11). §4.4 pinned where a group frame's id actually lives                                                                                                                                                                                    | None for spools: a spool never sees a root                                                                                                                                                         |
| 2026-08-16 | **Attachments (M5).** §4.5, §6.5, §7.3 and §9.5 added as fresh sub-numbers, so no existing cross-reference moved                                                                                                                                                                                                                                                                                                                                                                                                | **Spools only.** An attachment-capable spool advertises three new HELLO limits and answers five new records; one that does not omits them and is left alone                                        |
| 2026-08-17 | **Deferred attachment uploads (ADR 021).** §9.5's push half became a bounded MAY (C-9.5-5…9), priced in §10.1                                                                                                                                                                                                                                                                                                                                                                                                   | None. Invisible at a spool beyond a later `aput`                                                                                                                                                   |
| 2026-08-17 | **Formalisation and accuracy pass.** Requirement identifiers throughout, rationale separated from normative text, Appendices A and B added. Corrected against the implementations: the DM frame rule's unset-group and ratchet-header conditions and the group rule's exclusion of v1-wrapped chat (§4.4); `groupupdate` group photos as a second attachment reference shape (§9.5); the deferral rule's per-recipient evidence requirement, which is what confines it to DM scopes (§9.5); §5's shipped status | None. No wire field, derivation or vector changed                                                                                                                                                  |
| 2026-08-19 | **Profiles cross the plane (ADR 022).** §4.4 admits `type = profile` into both scope forms — matched on sender alone in the DM half (C-4.4-5…7), on the founding roster in the group half (C-4.4-13). It is the only carrier of `ProfileContent.prekey`, so without it an Internet-only peer could never learn a rotated prekey, re-establish a broken DM session, or receive the group sender-key seeds that ride as ctl DMs                                                                                   | None for spools. Clients: profile blobs now fold into the scope digest, so a member on an older build quarantines them (C-9.3-1) and reports itself unconverged for that scope until it is updated |
| 2026-08-23 | **The attachment MIME leaves the mesh frame (ADR 035).** §9.5's reference table drops `attachmentMime` from the `chat` row; C-9.5-1 generalises to "a frame need not name a mime"; new C-9.5-10 says where a fetcher gets one instead. Client-side only — §4.3 seals the whole frame, so a spool never observed the field                                                                                                                                                                        | None for spools, and no record, derivation or §13 vector changed. Clients: tolerate a reference with no mime (already required for `groupupdate`) and resolve the type locally                     |
| 2026-08-24 | **Capacity refusal (§7.1).** New S-7.1-10 and C-7.1-11 write down what a spool at its connection cap does — refuse the upgrade `503` with `Retry-After`, never a close code — and what a client does about it                                                                                                                                                                                                   | **Spools:** optional; a spool with no cap is unaffected. **Clients:** a refused upgrade is not a close code, so a client that reports only close codes shows a full spool as an unexplained transport error                     |
| 2026-08-25 | **Pair scopes (ADR 042).** New §3.5: a scope both members derive from their *identity* DH keys, so a pair that has only exchanged a contact card out of band (`docs/CONTACT_CARD.md`) can meet at a spool before a session exists. Carries the §4.4 DM frame set unchanged; subscribed only while an intro is pending plus a 48 h grace. §1.1/§1.4 wording, §3.4 row, §10.1 bullet, §10.3's identity-file row narrowed to *conversation* scopes, §12 constants, four §13 rows appended                                                                                                                                                                                              | None for spools: one more opaque id. Clients: a new label family under `knit/scope/v1/pair/…`; no record, no existing vector moved                                                                                                |
| 2026-08-30 | **The accounted set (ADR 062).** New §9.6: a pulled blob that passed §4.4, bridged, and that local custody did not keep is counted as held and never pulled again (C-9.6-1…4), with §12.2 gaining the set bound. Closes the divergence §9.3 was written for, arriving through the one door §9.3 does not cover — a *valid* blob in the 24–48 h band between the mesh custody TTL and the scope TTL, which no client could ever fold into its digest | None for spools. Clients: a scope that has been reporting `converged = false` for the back half of the spool's retention should now settle, and stop re-pulling that band on every reconnect |
| 2026-09-12 | **The commons (§7.4).** One shared scope per spool for a private relay's membership: the invite grammar, the two derivations (the spool's bare-hash id under the transport-plane prefix, the members' HKDF seal keys), the HELLO advertisement that never carries the id, pinned bounds, no creation gates, the non-striking spool-wide push budget, and the client half — a `profile`-plus-`commons` frame set, a post door that bypasses §9.4, bounded deferral of a post ahead of its author's profile, accounted-by-construction, the member's own profile kept live, single-spool affinity. §1.4 wording, §3.4 row, §12.2 defaults, five §13 derivation rows and two record vectors appended | **Spools:** optional; a spool with no commons omits the field and is unaffected. **Clients:** a new `commons` mesh frame type (non-custodial, additive) and a new label family under `knit/spool/v1/commons…`; no existing record, derivation or vector moved |
| 2026-09-13 | **Client hardening against a hostile spool (ADR 2026-09.amzn).** §9.3 gains C-9.3-3 (an invalid entry may go once unlisted) and C-9.3-4 (the event path never quarantines); §9.5 C-9.5-11 (an attachment quarantine may expire at the scope TTL); §9.1 C-9.1-3…5 (an over-long `list` is refused whole; a silent spool is dropped after consecutive unanswered requests; a refused scope is parked, not re-`sub`bed every tick); §12.2 rows for the three. All client-side | None for spools. Clients: none of it is observable on the wire beyond fewer records — no record, derivation or vector moved |
| 2026-09-14 | **The deferral's evidence names a plane (ADR 2026-09.xmte).** §9.5's non-normative reference-client paragraph: the ack half of the push-half deferral counts only a receipt that arrived over a short-range radio. Read plane-agnostically it deferred an upload on the strength of a receipt that had itself crossed the spool, so a peer already out of radio range waited out the sighting window. C-9.5-5…9 are unchanged — they never named a plane | None for spools. Clients: a member that defers less, which no spool can tell apart; no record, derivation or vector moved |
| 2026-09-12 | **Send-side moderation (§7.5).** One optional HELLO bool, `moderation`, by which an operator asks clients to run their on-device content screen before sending and to withhold what it flags, with no sender override; strictest wins across a multi-homed scope; receive-side behaviour untouched; no data-path change at the spool. §10.2 bullet, one §13 record vector appended | **Spools:** optional; a spool that does not set it omits the field and is unaffected. **Clients:** tolerate-and-ignore until the client half lands; no existing record, derivation or vector moved |
| 2026-09-13 | **The direct push (§9.4 C-9.4-3, ADR 2026-09.y5f3).** A member may push a frame it does not custody — today one class, a room post's `relay = false` delivery tick at its ride deadline — under the ordinary §4.4 rule, C-9.2-1 and the size bounds, and must account it per §9.6 (C-9.6-1 gains the second writer). Appendix A row for `ScopeSync.pushDirect`. All client-side | None for spools: a pushed blob is a pushed blob. Clients: none of it is observable on the wire — no record, derivation or vector moved |
| 2026-09-15 | **The deferral reads both ends, and not before an ack could exist (ADR 2026-09.p7j8).** §9.5's non-normative reference-client paragraph again: the evidence half is one fact read from whichever end of the DM the member is — the author's receipt over a radio, or the recipient's own arrival plane — and a missing ack counts for nothing until 60 s after the frame's `sentAt`, because a client that wakes on a local custody change asks first on the send itself. Without the first, a recipient re-uploaded every photo a radio had just handed it; without the second, the gate never fired at all. C-9.5-5…9 are unchanged | None for spools. Clients: a member that defers more, which no spool can tell apart; no record, derivation or vector moved |
| 2026-10-13 | **`ticket` joins the error registry (§7.2, §7.3).** B-7.2-8 says where it is emitted — an `ent`, and a `turnreq` or `aput` on a connection whose HELLO's `entGates` gates the verb — and that `budget` is one of `aput`'s words; S-7.3-3 and the `aput` row name the files gate. The entitlement records themselves stay in `docs/VOICE_CALLS.md` §2.6 (knit-spool ADR 2026-10.h6pt, knit-next ADR 2026-10.8t2y) | **Spools:** only one with a ticket key emits it. **Clients:** read it as no refused `sub`, and on `aput` stop uploading there as C-7.6-24 says; no record, derivation or vector moved |
| 2026-09-14 | **The relay invite link (§7.4 note, `docs/RELAY_INVITE.md`).** A non-normative pointer: the reference client mints and accepts the relay, its token and its commons secret as one `https://getknit.app/r#…` link, applied on one confirmation. Client-side only; the link never reaches a spool | None for spools. Daemons SHOULD print the link beside `knit-commons:v1:…`; no record, derivation or vector moved |
| 2026-10-15 | **TURN credentials, entitlement tickets, STUN and casts (§7.6, §7.7; knit-spool ADR 2026-10.bxsg, knit-spool ADR 2026-10.h6pt, knit-spool ADR 2026-10.3wdy).** Four optional HELLO capabilities, each signalled by its presence: `turn` with `turnreq`/`turncred`, short-lived TURN REST credentials that name no scope; `ent`/`entGates` with an `ent` record presenting an Ed25519 ticket that gates `turnreq`, `aput` and `cast` per connection, and a TURN username suffix hashed from the ticket's daily pseudonym; `stun`, a credential-free STUN list; and `cast`, a sealed frame fanned out live to a scope's other subscribers and never stored, under its own seal (`sealv = 0x04`). New error code `ticket` (B-7.2-8); B-7.1-8 gains its one exception, a client record with no `q`. §10.1 bullets, §11 rows, §12 constants and §13 vectors appended | **Spools:** optional; a spool that enables none of them omits every field and is unaffected. **Clients:** tolerate-and-ignore until the client half lands; no existing record, derivation or vector moved |
| 2026-10-16 | **Our own unanswered reset keeps its scopes (§3.1 C-3.1-4, C-3.1-5; ADR 2026-10.j67x).** While a member's own reset over a root it held is unanswered, it keeps the replaced root's scope (retiring) and derives the new root's, and it may seal that one reset — the `chat` flagged `FLAG_RESET` with the reset's init — into the retiring scope, the one named exception to C-3.1-3 (C-4.4-3 points to it); a reset of its own that is no longer the unanswered one goes into no DM scope; §10.1 names the timing edge the hand-over shows a spool. Before it the confirmed-only bound dropped both scopes for the wait, and a reset to a peer only a relay reached never arrived. All client-side | None for spools: the reset is an ordinary sealed v2 DM, admitted by §4.4 unchanged. Clients: no record, derivation or vector moved |
| 2026-10-17 | **A ticket's size claim (§7.6: `am`, S-7.6-31, C-7.6-32; knit-next ADR 2026-10.s3ep, knit-spool-coordinator ADR 2026-10.3aqb).** A ticket gains an optional `am`, the largest attachment its holder may `aput`, in bytes of `A` rounded down to whole chunks. Where `files` is gated, a spool refuses a larger `aput` with `err ticket` `size` (S-7.6-22's word list, B-7.2-8): never a strike, nothing stored or charged. A client does not send one, and reads the refusal as too large for that relay, not as a lock. §10.1 names the issuer's link from `ps` to an account, §11's blind-ticket row says what a `v: 2` would need, and §12.2 gains the claim's default. In passing, B-7.2-8's two rows became one, and it and the §7.3 `aput` row point at §7.6. A client's exchange with an issuer, free accounts included, is `docs/VOICE_CALLS.md` §2.6 (C-7.6-27 amended, C-7.6-33 onward) | **Spools:** optional; a spool that does not read `am` ignores the key (B-2-2) and admits the upload as before, and only a connection whose ticket carries `am` can see `size`. **Clients:** read `size` as above; a ticket without `am` changes nothing. No existing record, derivation or vector moved; §13 gains `tkFilesAm` and `sigFilesAm` |
| 2026-10-17 | **Proof of bytes skips a DM photo's upload for good (§9.5 C-9.5-6, C-9.5-8, §10.1; ADR 2026-10.vy27).** C-9.5-6 gains one exception: a member holding per-recipient proof that the recipient holds the bytes MAY skip the push half for that attachment for good. C-9.5-8 names that proof — the bytes reaching the recipient over a short-range radio, or its own statement over one, after its hash check, that it holds them — and says what never is: an ack, a sighting, a frame-only plane, a group scope. A new non-normative reference-client paragraph describes the record and the holder query behind it, and the one proof round an author holds before a push when the recipient is linked; §10.1 prices the hint an upload that never happens gives, and §10.4 the unsigned answer the author's half trusts. C-9.5-9 is unchanged: frames are never deferred | None for spools. Clients: a member that uploads less, which no spool can tell apart; no record, derivation or vector moved |
| 2026-10-18 | **A frame's id has the shape its type is minted with (§4.4 C-4.4-14; knit-next ADR 2026-10.9qr4, #178).** After the decode and before the signature, a member refuses a blob whose envelope `id` is not `profile-<senderId>-<sentAt>` on a `profile`, 11 base64url characters on a `talk`, or a canonical 16-byte base64url id on any other type, and quarantines it like any other failure (C-4.4-2). An id is bound as UTF-16 on Android, where SQLite drops a leading U+FEFF, so a twin under a marked id took the real frame's rows there and, held in custody, was never accounted and was pulled again on every connection. Every build and both clients already mint only these shapes                                                                                                                                                                              | None for spools. Clients: a frame no client mints is quarantined; no record, derivation or vector moved                    |
| 2026-10-22 | **The commons takes reactions and attachments (§7.4 C-7.4-6 amended, C-7.4-13, C-7.4-14; §4.5, §9.5; knit-next ADR 2026-10.xhfr).** A `commons` post carries exactly one of a `chat` and a `reaction`. A chat's attachment names its type and its own key beside the hash, so the blob is ciphertext as §4.5 always required and a phone holding the same picture cannot compute its address; a reaction is applied latest-`sentAt`-wins and only to a post of the same room. A commons attachment is fetched only through the scope, from the member's own record of the post, and a fetch the spool cannot answer is retried while the post is fresh, then slowly. A non-normative note describes how the reference client tells a rotated invite from a quiet room | **Spools:** none — S-7.4-5 already gated the records. **Clients:** an older client quarantines a reaction (it has no `chat`) and an attachment post; no record or derivation moved; `vectors/wire-v1.json` gains `commonsPostAttachment` and `commonsReaction` |
| 2026-10-22 | **A spool may answer to two names while it is renamed (§7.6: S-7.6-14 amended, S-7.6-47; knit-spool ADR 2026-10.zprp).** A ticket's `aud` must be one of the spool's own names: the host its members reach it by, or, while it is being renamed and both names reach it, its old name and its new. A ticket for either is accepted, HELLO names neither, and dropping a name refuses a later `ent` for it with `audience` while a held ticket stays held. A note says why a rename needs this and what it costs: an issuer that derives `ps` from `aud` gives one account a pseudonym per name, so every bound kept per pseudonym counts that holder twice until the old name is dropped | **Spools:** optional; a spool with one name changes nothing, and the reference daemon takes the second name as `SPOOL_TICKET_AUDIENCE_ALIAS` from `0.5.0-dev.2`. **Clients:** none; a client already holds only tickets for the host it dialled. No record, derivation or vector moved |
| 2026-10-23 | **`CTL_SCOPE_CONFIG` goes on the wire (§5; ADR 2026-10.8kfx).** The reference client decodes ctl 7 in the DM and group forms and applies it last-writer-wins on `(version, issuer)`, keeping each issuer's newest config per conversation; C-5-4 now says `version` is a clock (minutes since 2026-01-01T00:00Z) and that a receiver holds a version ahead of its own clock and reads it once its clock reaches it, never refusing one so a group member's leave drops theirs alone. It does not issue one yet. Status note and Appendix A updated | **Spools:** none; the config is a sealed ctl inside an ordinary frame. **Clients:** an older build consumes ctl 7 as the chain-advancing no-op. The mesh's `vectors/wire-v1.json` gained `messageContentScopeConfigDm` and `messageContentScopeConfigGroup`; no record, derivation or §13 vector moved |
| 2026-10-23 | **Homes place each scope, and the client issues configs (§5 status, §5.1; ADR 2026-10.8kfx).** A DM, pair or group scope is synced at its own relays: what its config names and the phone may dial, `public-1` while a peer has never sent a config, the home for a DM, and the person's own relays. A DM config names the two homes; a group config names the group's one relay, moved by any member after a jitter when it drains. Non-normative client policy | **Spools:** none. **Clients:** a build without homes keeps syncing every scope at every relay it holds, and meets a homed peer at `public-1` while that peer has its config unread |
| 2026-10-24 | **A commons post may carry its body's formatting (§7.4 C-7.4-6 note; knit-next ADR 2026-10.p95v).** A `chat` gains an optional `s`, its style ranges as one byte string beside the plain body | **Spools:** none — the record is opaque to them. **Clients:** an older client skips the key and shows the text plainly; `vectors/wire-v1.json` gains `chatContentStyles` |
| 2026-10-24 | **One spool runs several commons rooms (§7.4: S-7.4-1, S-7.4-2, S-7.4-3, S-7.4-4, S-7.4-5, C-7.4-11 amended; S-7.4-15, B-7.4-16, C-7.4-17, C-7.4-18, S-7.4-19, B-7.4-20 new; ADR 2026-10.wqu2).** A new optional HELLO field, `rooms`, lists every room a spool runs, each entry led by a `tag`, the first 8 bytes of `SHA-256("knit/spool/v1/commons-tag" ‖ scopeId)`, which a spool computes from the id it holds and a member from the id it derives; `commons` stays as the first entry. Bounds, `attach` and the push budget are per room, under a second, spool-wide budget; `moderation` stays spool-wide; a spool with no token keeps names off its HELLO. A member never leaves a room on the strength of another room's invite. Notes say what a client that predates `rooms` gets in a second room, and why the hazard is documented rather than forbidden; §1.4 and §7.5 wording, a §10.1 bullet, a §12.1 row, §12.2 rows and §13 vectors appended | **Spools:** optional; a spool running one room may keep sending `commons` alone, but SHOULD add `rooms`; one running several MUST send both and enforce both budgets. Whatever its room count, a spool with no access token SHOULD drop room names from its HELLO, `commons.name` included (S-7.4-19). **Clients:** read their room by tag where `rooms` is present, else as before; one that predates `rooms` sees the first room on every spool. No derivation or existing vector moved; §13 gains `commonsTag`, `commonsSecret2`, `commonsScopeId2`, `commonsTag2` and `helloSpoolRooms` |
| 2026-10-25 | **A spool may name several TURN servers, and a phone relays through the one nearest it (§7.6: S-7.6-48, S-7.6-49, S-7.6-50, C-7.6-51, C-7.6-52, C-7.6-53, C-7.6-54 new; C-7.6-12 refined; ADR 2026-10.pfzn, knit-spool ADR 2026-10.u5f4).** A spool names up to four TURN servers in HELLO as `turnHosts`, the `host:port` of each one's UDP listener in server order. A `turnreq` may name one in `host`, and its `turncred` carries that server's URLs alone, signed under that server's secret; an absent or unknown `host` selects server 1, under budgets shared across servers. A client measures the listed servers by STUN Binding round trip over UDP when its network changes, never during a call, names the one it ranks best, and hands its ICE agent one TURN server per call instead of up to two. A refusal with 486 or 508 marks a server for 5 minutes, and a side whose description has not yet gone out gathers once more on the next one. Four notes say why one box per call, why the phone measures, why server 1 is the fallback and why a side moves on only before its description leaves; a §10.1 sentence and §12 rows | **Spools:** optional; one with a single server sends one entry, or none if it has no UDP URL, and one that predates `turnHosts` sends none and ignores `host` (B-2-2). **Clients:** one that predates `host` sends none and gets server 1, today's box; a new client facing an older spool behaves as before. No existing record, derivation or vector moved; §13 gains `helloSpoolTurnHosts` and `turnreqHost` |
| 2026-10-25 | **A spool changes its commons rooms without a restart (§7.4: S-7.4-3 amended; S-7.4-21 new; ADR 2026-10.dn2a, knit-spool ADR 2026-10.hs75).** A spool may start running a room, stop running one or change one's entry while it runs. A room it starts running exists before any HELLO advertises it; one it stops running is an ordinary scope from then on. Since a HELLO is never revised, the spool closes `1001` exactly the connections subscribed to a room it stopped running or whose bounds or `attach` it changed, and their next HELLO says what the room now is. A note says why those connections and no others; the §7.1 close-code line names `1001`; the §7.4 intro and the rotation notes stop saying a rotation is a restart | **Spools:** optional; one that changes its rooms only by restarting conforms as before. One that changes them live MUST create a new room before advertising it and close `1001` the subscribers of a room it retires or reshapes. **Clients:** none: a client already reconnects on any close and reads its rooms from each HELLO. No record, derivation or §13 vector changed |
| 2026-10-27 | **A direct link between the pair is proof of bytes too (§9.5 C-9.5-8, §10.4; knit-next ADR 2026-10.a5yj).** C-9.5-8's proof of bytes is learnt over a phone-to-phone path that carries the bytes: a short-range radio, or a direct link between the pair (`docs/DIRECT_LINKS.md`); a spool is named among what never is. The reference-client paragraph lets the recipient write itself for bytes off a direct link and the author ask its holder query over one; §10.4 notes that an answer over a direct link, whose lane is keyed inside the pair's ratcheted signal, does not widen the unsigned-answer limit | None for spools. Clients: a member that uploads less, which no spool can tell apart; no record, derivation or vector moved |
| 2026-10-28 | **A signal lane, first for typing cues (§7.8: S-7.8-1 to S-7.8-8, C-7.8-9 to C-7.8-16 new; B-7.1-8 and S-7.7-2 amended; ADR 2026-10.97vs, knit-spool ADR 2026-10.2q49).** A new optional HELLO key, `sig`, and a `sig` record both ways: a cast's shape, fanned out live to a scope's other subscribers and never stored or answered, with budgets of its own per connection, per address and spool-wide, and no ticket in the way (S-7.8-4). Its own seal, `sealv = 0x05`, with the labels `knit/scope/v1/snonce` and `knit/scope/v1/sig`. The signal set is a `typing` cue on a DM or group scope (C-7.8-13). B-7.1-8 and S-7.7-2 now name casts and sigs as the two client records with no `q`. §10.1 bullet, §11 rows, §12 constants and §13 vectors (`helloSpoolSig`, `sigRecord`, `sigTyping`, `sigSeal`) appended | **Spools:** optional; one that leaves `sig` out of HELLO is unaffected, and a spool on knit-spool 0.8.0-dev.2 carries sigs with no configuration. **Clients:** a client that predates `sig` ignores the HELLO key (B-2-2) and skips an inbound `sig` as an unknown record, never closing or striking; no existing record, derivation or vector moved |
| 2026-10-28 | **A direct link's offer and answer ride the signal lane (§7.8: C-7.8-13 amended, C-7.8-17 new; §10.1 bullet and §11 row revised; knit-next ADR 2026-10.a5yj).** The signal set gains `link`, a direct link's offer or answer, on the pair's own DM scope alone. A client sends one as a sig, through every spool that advertises `sig`, which no ticket gates, and never as a cast: a spool without `sig` carries no link signal. The cast set stays the walkie's `talk` | **Spools:** none; the lane is content-blind. **Clients:** a client that predates the revision drops a `link` sig as a kind outside its signal set, so the offer goes unanswered, as it does from a build without links; no record, derivation or vector moved |
| 2026-10-31 | **A spool may cap the live subscribers of one scope (§6.4: S-6.4-6 new, with a note; §10.4 paragraph; knit-spool ADR 2026-10.fxcs).** A spool MAY refuse a `sub` entry `quota` when the scope already has as many live subscribers as its cap allows. A commons room and a connection re-subscribing to a scope it holds are exempt. It bounds the copies every push, cast and sig into a scope leaves as, which no per-connection budget does, against a party that subscribes many connections to a scope id it learned. §10.4 states the lockout this adds, inside the harm it already accepts | **Spools:** optional; a spool with no cap is unaffected. **Clients:** none: a `sub` refused `quota` is already parked (C-9.1-5), so a client that predates the rule behaves correctly; no record, error code, derivation or vector moved |
| 2026-11-14 | **A restore carries each DM scope's anchor (§3.1: C-3.1-6 new, C-3.1-4 amended, two notes and a §10.3 row; knit-next ADR 2026-11.dgj2, #324).** A member's own backup MAY carry, per DM peer, the live scope's id and seal keys; after a restore, while its restore reset is unanswered and for up to `restoreAnchorWindow` (30 days), re-sending the reset before the spool's retention drops it, the member keeps that anchor subscribed as C-3.1-4's retiring scope, so the one refill C-3.1-5 allows lands where the peer still reads. No wire, vector or spool change; a peer needs no new build. |
| 2026-11-26 | **The reference client keeps the accounted set across a restart (§9.6 note; knit-next ADR 2026-11.p76f).** C-9.6-4 already permitted it. DM and pair scopes only, per (spool, scope); a commons and a frame whose open may succeed later stay in memory, so a restart re-pulls those once. No wire, vector or spool change; a spool sees fewer pulls after a client restarts. |
| 2026-12-04 | **A member's post-quantum keys ride its DM and pair scopes (§4.4: C-4.4-5 to C-4.4-7 and C-4.4-12 amended, C-4.4-15 to C-4.4-18 new; C-9.4-1 and C-9.4-2 amended; knit-next ADR 2026-11.d97g, knit-ios ADR 2026-12.w2fp).** An amendment shared by the Android and iOS clients. A DM or pair scope takes a `pqkeys` frame from either member, matched on sender alone as a `profile` is; a group scope and a commons take none. A member keeps its own live, as one persisted wrapper of its published frame (the same payload under a new id, a fresh `sentAt` and a new signature), in each live scope whose other member's pinned profile carries the post-quantum bit, re-wraps it at half the scope's retention before a round pushes, and folds it into its local digest, accounting each wrapper it pushes so a replaced one is never pulled back. A pulled `pqkeys` is delivered to the member alone and never flooded on to the mesh. C-4.4-7 also names every DM ratchet version a member admits: v3 (ADR 059, admitted since 2026-08-29 though the requirement still said v2) and the post-quantum v4 | None for spools: a wrapper is an ordinary blob. Clients: one that predates the type quarantines a `pqkeys` blob (C-9.3-1), which is why none is pushed to a member without the bit; no record, derivation or §13 vector moved |
| 2026-12-07 | **A member's own re-seal of a DM rides its peer's live DM scope (§4.4: C-4.4-19 new; §9.6: C-9.6-1 amended, C-9.6-5 new; the relay-reroot contract §3, revisions 3 to 8; knit-next #325, #392).** A re-seal keeps its DM's id with new bytes, and custody keeps the first bytes under an id, so a scope refilled from custody carried only the original. The member now counts its newest re-seal as held in the peer's live DM scope its sealing root derives, until `sentAt + ttlMs`, the root moving on, or the DM's stored message being acknowledged, folds and pushes it like the `pqkeys` wrapper, and accounts each push. C-9.6-1 reads "does not hold this blob": a pulled re-seal whose original custody keeps is accounted. C-9.6-5: a DM to the member that the client's own dedup dropped, with no message stored and bytes custody does not hold, is pulled once more past the dedup window. A start re-seals what its hold carried at most once per mark, and a deleted message's re-seal leaves the hold. | **Spools:** none; a scope already holds any blob under any id. **Clients:** an older client pulls a re-seal it may not open, accounts or custodies it as before, and converges; no wire, vector or derivation change. |
| 2026-12-07 | **A floor-refused copy is pulled again once its init is adopted or the floor ends (§9.6: C-9.6-2 amended, C-9.6-6 new; the relay-reroot contract §4, revisions 13 and 15).** The reference client keeps such a copy accounted in memory, apart, and un-accounts it and marks its scope at the adoption or the floor's end, so the next connected round pulls it, rather than only after a restart. No wire, vector or spool change. |
