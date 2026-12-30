# Forward secrecy for DMs — the epoch-rekey ratchet (crypto scheme v2)

Status: **implemented** · plan approved 2026-08-14 · landed in phases (crypto core → wire → schema →
receive → send → reset hardening → observability). The group scheme that builds on it is
`docs/GROUP_FORWARD_SECRECY.md` (the v2 group form — both landed in this one unreleased bump). This document is the normative spec for the v2 DM
crypto scheme; `mesh/crypto/ratchet/` is the reference implementation and
`RatchetCryptoTest`/`RatchetEngineTest` are the executable anchors (an iOS/CryptoKit port implements
this file, not the Kotlin). Crypto scheme **v3** (ADR 059, 2026-08-29) is this same ratchet — chain, epochs,
header and bootstrap unchanged — with a derived nonce, a header-bound AAD and a compact plaintext; §4, §5
and §6 carry the deltas inline rather than as a separate document. Scheme **v4** (ADR 2026-11.d97g, 2026-12-04)
is the form a session's first frames take when its root mixes in an ML-KEM-1024 secret; §2.1, §5 and §7 carry it.

## 1. Why, and why this shape

The v1 scheme (static keys: per-message random AES-256-GCM content key, HPKE/X25519-wrapped per
recipient — `docs/ARCHITECTURE.md` §crypto) has no forward secrecy: record ciphertext today,
compromise the identity key file whenever, decrypt everything ever sent. That is tolerable for a
proximity mesh and fatal for the planned internet relay plane, whose relays hold sealed frames at
rest — every relay disk would be a harvest-now-decrypt-later honeypot. The ratchet therefore ships
*before* that plane, and doubles as its key source: scope derivation needs a ratcheted pairwise
secret (§8).

Three decisions were locked by the maintainer up front:

1. **Epoch-rekey ratchet, not a full Double Ratchet.** PFS at *epoch* granularity (a bounded window
   of messages shares a compromise fate) in exchange for a much smaller state machine. The mesh's
   delivery model — verbatim ciphertext re-served for 24 h, permanent mid-chain holes from custody
   quota eviction, no ordering anywhere — punishes per-message DH ratcheting; epochs fit it.
2. **X3DH-style bootstrap via a signed prekey published in the profile.** DMs stay offline-first:
   the first message to a peer whose profile is pinned is self-contained (no round trip), exactly
   like v1's encrypt-to-static-key, but forward-secret once the prekey rotates.
3. **Session state in Room** (`knit.db`, SQLCipher): ratchet advance + message insert + skipped-key
   consumption commit in **one transaction**, which closes the classic crash window between "state
   advanced" and "plaintext persisted". Cost: a DB wipe loses sessions — handled by the session
   reset path (§7), which is required anyway for reinstalls.

Scope: **DMs only.** Groups keep the v1 per-member wrap (group key state is its own future design),
the Nearby broadcast room stays plaintext by design, receipts/reactions stay cleartext-signed
(their encryption is a separate roadmap item). *(Both since landed in the same v2 train: the group
form in `docs/GROUP_FORWARD_SECRECY.md`, sealed receipts/reactions as ctl values 5/6 in
`docs/ENCRYPTED_RECEIPTS_REACTIONS.md` — the ctl registry grew, everything else here is unchanged.)*

## 2. Keys

| Key | Lifetime | Where | Purpose |
|---|---|---|---|
| Identity X25519 (`IK`) | device lifetime | `filesDir/identity.key` (Tink HPKE keyset; raw scalar extracted for v2) | X3DH identity DH; also v1 HPKE. Public half is the `hpkePub` already in `PublicKeyBundle` — **nothing about identity or nodeId changes** |
| Identity Ed25519 | device lifetime | `identity.key` | frame signatures (unchanged); signs prekeys |
| Signed prekey (`SPK`) | rotates every 7 d; privs kept: current + 4 (~35 d) | `identity.key` (`Stored.prekeys`, additive field) | X3DH medium-term DH base; survives DB wipes so in-flight inits stay openable |
| X3DH ephemeral (`EK`) | one derivation | never stored (pub rides the init until confirm) | binds root freshness |
| Epoch keypair | until superseded + acked + 48 h; while a replaced root drains the acked rule pauses for every older root's epochs, not only `prevRoot`'s, so back-to-back resets hold them to the cap (see §9, item 2) (≤16/peer, 30 d hard cap) | `ratchet_local_epochs` | per-epoch DH; **its retention is the PFS window** |
| Chain / message keys | delete-as-you-go; skipped keys ≤48 h | `ratchet_recv_epochs` / `ratchet_skipped_keys`, each row tagged with the root that derived it (`rootTag`, §4) | per-message AEAD keys |

Reusing the HPKE X25519 identity key for X3DH is safe by domain separation: every v2 derivation is
labeled `knit/dm/v2/...` (HKDF-SHA256), disjoint from RFC 9180's internal labels. This is the same
posture Signal-family protocols take with their identity keys, and it keeps `PublicKeyBundle` —
whose hash **is** the nodeId — byte-identical.

### 2.1 Signed prekey publication

`ProfileContent` gains an additive nullable field:

```
PrekeyInfo { id: Int, pub: bytes(32), sig: bytes(64) }   // sig = Ed25519 over spkSigningBytes
spkSigningBytes(id, pub) = "knit/dm/v2/spk" ‖ u32be(id) ‖ pub
```

The profile frame's Ed25519 signature already covers the field; the *detached* `sig` exists so the
prekey stays re-verifiable once stored apart from its frame (the `peers` row), and so a non-Knit
implementation can verify a prekey in isolation. Receivers verify `sig` against the (self-certified,
immutably pinned) bundle before adopting. Rotation mints `id+1`, bumps `profileVersion`, and rides
the ordinary profile re-flood; a *newer* profile carrying `prekey = null` clears the pin (peer
downgraded — outbound falls back to v1). A prekey whose signature verifies but which X25519 refuses as a
public key (a low-order point, #172) is treated exactly as an absent one: it is not pinned, and a newer profile
carrying it clears the pin. A seal that still meets a refused key — a prekey pinned before this rule, or a peer
identity key — is "cannot seal", never an error: the sender takes the same fallback it takes without a prekey.

**Not for a locked peer** (ADR 2026-11.d97g, Phase 1e). Once a peer's post-quantum identity key is pinned from
its first verified `pqkeys` frame, the peer is *locked*: a newer profile carrying `prekey = null`, or without
`CAP_RATCHET` / `CAP_CRYPTO_V3` / `CAP_INLINE_ACK`, clears neither the prekey pin nor those bits, and nothing falls
back to v1 (inline acks are locked since pqxdh revision 42: every build that can pin a post-quantum key reads them, and
clearing the bit would only move the delivered tick onto an extra sealed frame).
A DM to a locked peer is sealed post-quantum, or on a classical root already held, or it waits.
The lock is what keeps a forger from talking a pinned peer back to a classical scheme; its receive half is §7.

## 3. Session bootstrap (X3DH, no one-time prekeys)

Initiator A → responder B (B may be offline; A holds B's pinned profile = `IK_B` + `SPK_B`):

```
DH1 = X25519(IK_A, SPK_B)      // binds A's identity
DH2 = X25519(EK_A, IK_B)       // binds B's identity + EK freshness
DH3 = X25519(EK_A, SPK_B)      // the FS core: both inputs deletable/medium-term
sessionRoot = HKDF-SHA256(ikm = 0xFF*32 ‖ DH1 ‖ DH2 ‖ DH3, salt = 0*32, info = "knit/dm/v2/x3dh", L = 32)
```

One-time prekeys are a deliberate omission: a serverless mesh cannot track consumption. The cost is
X3DH's standard replay caveat (a captured init can be replayed to re-create the same root — §7's
idempotence rules make that a no-op, and the frame signature prevents third-party forgery).

B computes the mirror (`x3dhRespond`) from the init riding the first frame(s): `EK_A` pub +
`pkid` + the sender's pinned bundle. Everything B needs arrives with the frame — `verifyInbound`
already requires the sender's profile before any DM is processed, so "profile pinned" is an
invariant, not a new requirement.

## 4. Epochs and message chains

Each direction advances through numbered **epochs**. The sender of epoch `se` mints a fresh X25519
pair `(ek, ekPriv)` and DHs against the peer's newest contribution (`pe` = which of the *receiver's*
epochs supplied the base; `pe = 0` means the receiver's SPK — exactly the one the attached init's `pkid` names,
never a newer one the sender has pinned since, because that is the key the receiver resolves (#174) — which is
only legal while an init is attached; both numbers are bounded `0..MAX_EPOCH_NUMBER` on the wire, and a header outside those
bounds is `BAD_HEADER` — never a missing-key report, which would drive the reset heuristic below):

```
epochSecret = HKDF-SHA256(ikm = X25519(ekPriv, basePub), salt = sessionRoot,
                          info = "knit/dm/v2/epoch" ‖ dir ‖ u32be(se) ‖ u32be(pe), L = 64)
  dir        = 'i' when the epoch's sender initiated the session, 'r' otherwise
  chainKey_0 = epochSecret[0..31];  epochExport = epochSecret[32..63]
msgKey_n     = HKDF(chainKey_n, salt = 0*32, info = "knit/dm/v2/mk", 32)
chainKey_n+1 = HKDF(chainKey_n, salt = 0*32, info = "knit/dm/v2/ck", 32)
```

AEAD: AES-256-GCM (128-bit tag), key `msgKey_n`. **v2:** a 12-byte random IV carried in
`EncEnvelope.nonce`, **AAD = the unchanged v1 header** `"$id|$senderId|$sentAt|$thread"`. A tampered
ratchet header changes the derived key (the AEAD fails), and the whole content — header included — is
under the frame's Ed25519 signature, which is verified before decrypt; the header needs no second
integrity mechanism. **v3 (ADR 059):** nothing random rides the wire —

```
aad_v3   = aad_v2 ‖ "knit/dm/v3/hdr" ‖ u32be(se) ‖ ek ‖ u32be(pe) ‖ u32be(n) ‖ u8(flags)
                  ‖ (init ? 0x01 ‖ eph ‖ u32be(pkid) ‖ u64be(at) : 0x00)
nonce_n  = HKDF(msgKey_n, salt = 0*32, info = "knit/dm/v3/nonce" ‖ aad_v3, 12)
```

The nonce derives from the **message** key, not the chain key, so a stored skipped key (all that
`ratchet_skipped_keys` keeps) still opens its frame, and each rung of the open ladder and each root
candidate derives its own; the AAD is mixed in so a send-chain rollback (a restored database re-sealing
under the same index) gets a distinct nonce from the fresh frame id, restoring v2's (key, nonce) posture.
Binding the header into the AAD is what makes the sentence above true for a frame that carries *no*
signature (the unsigned live-link tick, §6): `flags` and `init.at` are the two header fields the derived
key does not already bind.

**`sessionRoot` is static per session — there is deliberately no cumulative root chain.** A chained
root (`RK_n = KDF(RK_{n-1}, DH_n)`) requires processing a peer's epochs in order, and this mesh
*guarantees* permanent holes: custody evicts oldest-by-`(sentAt, id)` under a 200-per-sender quota,
so a wholly-evicted epoch would wedge the session forever. Independent epoch derivation means any
subset of epochs, in any order, decrypts; a lost epoch loses only itself. Post-compromise healing
survives at **round-trip granularity**: each side's next epoch uses a fresh DH pair, so once both
sides have rotated after a compromise (and the attacker has lost live access), new epoch secrets are
out of reach even with the root.

**Advance rules** (sender starts a new epoch when any fires):

1. session init (epoch 1);
2. first send after the peer's newest contribution advanced past the current epoch's base — the
   healing half of the ratchet: every conversational turnaround rekeys;
3. `sendCount ≥ 200` — one epoch can never exceed the per-sender custody quota, so a re-served
   backlog spans at most ~2 epochs of skipped-key work;
4. epoch age ≥ 24 h — the custody TTL: no legitimately re-deliverable frame belongs to an epoch
   more than one retention generation old;
5. (forced) after a root change — race adoption or session replacement nulls the send chain.

`ek` rides **every** frame, not just the first of an epoch: with permanent holes, no particular
frame's arrival can be load-bearing. Each frame fully describes how to derive its epoch.

**Numbering is monotone across an *adopted* replacement** (§7): the receiving side keeps its own
`se` counter running, so a reused `(peer, se)` can only follow a device wipe — which also discards the
old epoch privs — or a locally-originated **reset**, which re-initiates from scratch and does restart
`se` at 1. On the peer's side two eras then hold the same numbers, and the receive state keeps them apart by
root: every stored chain and skipped key carries `rootTag` (eight bytes of `HKDF(root, "knit/dm/v2/root-tag")`,
local storage only), and each root candidate reads only its own (ADR 2026-10.gcrd, #135). Purging at the
replacement was not enough on its own — the peer's old-era frames still drain under `prevRoot` afterwards, and
each stores its chain again under its old number. On ours, a reset's re-minted epoch *replaces* the dead era's key
of the same number (ADR 027); the dead-era keys numbered above it survive, which is how the peer's in-flight frames
still drain (§7).

**Adopting the peer's newest epoch as our next DH base is jump-damped.** Once we have an anchor
(`peerBaseEpoch >= 1`), an `se` more than `MAX_EPOCH_JUMP` beyond it is not adopted: the frame still
decrypts and delivers, we simply keep the older base. Without the damping a peer that jumped its own
numbering — buggy or hostile — pinned `peerBaseEpoch` where no later epoch could pass the monotone
test, and the healing advance rule never fired again for the life of the session. The bound is
deliberately **not** applied while unanchored (`peerBaseEpoch == 0`), because adopting a replacement
zeroes our anchor while the peer's numbering keeps climbing; refusing there would reject the peer's
next legitimate frame, and refusing a *frame* is `BAD_HEADER`, which drives no reset and so has no way
back. Refusing an *adoption* is recoverable by construction: our sends then name an epoch the peer has
swept, they report `EPOCH_GONE`, and that does trigger a reset.

**Only a fresh epoch under the active root moves the session's era** (ADR 2026-09.pz9g). Three things a
successful open records are claims about the era we hold *now*: adopting the peer's epoch as our next DH
base, raising `highestPeAcked`, and — for an initiator — confirming the session (which drops the init from
our frames). A frame drained under any other root says nothing about that era: under a kept `prevRoot`, a
race's other root, or a late race loser's (§7). Such frames open and deliver, and their chain is stored,
but they record none of the three. The receive rows make the rule exact without a flag: each row is tagged
with the root whose fresh derivation stored it, which already decided then, and only that root's candidate reads
it. The live-chain and skipped-key rungs therefore never record any of the three — in era it would repeat what the
first frame of the epoch recorded, out of era it would be wrong. The era is
the root, never the number of our epoch a frame names: a peer can seal under the new root against a key
of ours from the old era, and that frame is this era's.

## 5. Wire form (additive; see docs/WIRE_COMPAT.md)

`EncEnvelope` v2 (same type, `MAX_SUPPORTED_VERSION = 2`; `keys = []` — the message key is derived,
never wrapped, so `WrappedKey` has no v2 role):

```
EncEnvelope { v = 2, nonce, ct, keys = [], r: RatchetHeader }
RatchetHeader { se: Int, ek: bytes(32), pe: Int, n: Int, init: RatchetInit? , flags: Int = 0 }
RatchetInit  { eph: bytes(32), pkid: Int, at: Long }    // attached to EVERY frame until confirmed
flags: bit0 = RESET (§7) — read only while an init rides; set on a reset's fresh init, or on a reset
       sealed under an init the sender already had pending (the "marker", §7). v2 only: v3 binds it.
```

Old builds decode the envelope (ignoring `r`), hit `v > MAX_SUPPORTED_VERSION`, and take the
existing `UNKNOWN_ENVELOPE_VERSION` drop-locally-still-relay path; `canCarry` never inspects `v`
(rule 5 of WIRE_COMPAT), so mixed-version meshes carry v2 custody exactly like v1. Steady-state
overhead ≈ 50 B per frame (+ ~95 B while unconfirmed).

`EncEnvelope` **v3** (ADR 059; `MAX_SUPPORTED_VERSION = 3`) is the DM form only, shaped so every fielded
build still decodes — and therefore still *carries* — it:

```
EncEnvelope { v = 3, nonce = h'' (empty: derived, §4), ct, keys = [], r: RatchetHeader }   // header unchanged
ct           = AES-GCM(msgKey_n, nonce_n, aad_v3, MessageContentV2)                          // the labeled plaintext
```

`nonce` stays a required field carried empty rather than becoming nullable because `canCarry` decodes the
chat payload before custodying a frame: an envelope a pre-v3 build cannot decode is one no fielded build
would carry, which is the per-build custody rule ADR 006 forbids. The plaintext is the compact
`MessageContentV2` schema (integer keys, raw ids; `mesh/crypto/MessageContentV2.kt`), discriminated by the
envelope version, with a reserved label-0 version of its own. Old builds: decode, `v > MAX_SUPPORTED_VERSION`,
`UNKNOWN_ENVELOPE_VERSION`, carry. Group form stays v2 — and v3 is the DM form *by rule*: a group-addressed
v3 envelope is `RATCHET_BAD_HEADER` on every v3 build, so a compact group form is a new version (roster-gated),
never a v3 variant. That version is the next free one, not 4: v4 is the post-quantum init form below. Resets and
group-key ctl DMs stay v2; `MessageContentV2` reserves label 13 for a raw-seed `gk` and label 12 for length
padding, both additive under `ignoreUnknownKeys`.

`EncEnvelope` **v4** (ADR 2026-11.d97g, Phase 1a; `MAX_SUPPORTED_VERSION = 4`, `EncEnvelope.VERSION_DM_PQ`) is the
form of a DM frame that carries a **post-quantum init**, and of no other frame:

```
EncEnvelope { v = 4, nonce = h'', ct, keys = [], r: RatchetHeader }   // the named MessageContent, never the compact one
RatchetInit  { eph, pkid, at, pq: PqInit { kpkid: Int, kct: bytes(1568) } }   // pq: nullable, declared last
sessionRoot = HKDF-SHA256(ikm = 0xFF*32 ‖ DH1 ‖ DH2 ‖ DH3 ‖ ss_kem, salt = 0*32, info = "knit/dm/v4/pqxdh", L = 32)
ss_kem      = ML-KEM-1024.Decaps(the private key for kpkid, kct)
```

The initiator's frames are v4 from the init until the session confirms (messages, ticks, ctl and seed DMs,
resets), then v2 and v3 exactly as above under the post-quantum root; the seal picks the version from the session
row, never from the caller. The KEM prekey comes from the peer's `pqkeys` frame, not its profile, and `kpkid` has
its own id space. The AAD binds a 140-byte v4 header binding (`knit/dm/v4/hdr`, carrying `kpkid` and `SHA-256(kct)`)
and the nonce derives under `knit/dm/v4/nonce`. A v2 or v3 init carrying `pq`, and a v4 without it, are bad headers.
Old builds: decode, `UNKNOWN_ENVELOPE_VERSION`, carry. The full rules (readiness, the downgrade lock) are
the ADR's 2026-12-04 amendment and the pqxdh contract it cites.

Capability gating: `Protocol.CAP_RATCHET = 0x10` (append-only). Outbound v2 requires the peer's
pinned, authenticated profile to carry **both** the capability bit **and** a valid `PrekeyInfo` —
they travel on one signed frame, which is the stale-capability mitigation. Otherwise outbound stays
v1 (kept indefinitely; inbound v1 accepted forever). Outbound **v3** additionally requires
`Protocol.CAP_CRYPTO_V3 = 0x100` on the same pinned profile (`mesh/crypto/CryptoScheme`); a content the
compact codec cannot represent canonically seals v2 instead, never mangled.

## 6. Receive ladder and delivery semantics

The mesh re-delivers verbatim ciphertext routinely (60 s re-offer loop; the flood-dedup SeenSet is
in-memory, 10 min, reset per mesh session). Two consequences are baked in:

- **The pre-decrypt exists-gate**: `decryptAndDeliver` short-circuits any encrypted chat whose
  `env.id` is already in `messages` (the ack still runs, and a cleartext one still purges; a sealed DM
  receipt is re-sealed only in a new session root, when ours has left our custody, or past its re-arm
  floor, ADR 2026-10.8hn6).
  Without it, "delete the message key after use" would turn every custody re-serve into a
  `DECRYPT_FAILED`. It also spares v1 an HPKE unwrap per re-serve.
- **The open ladder** (engine, pure), over the root candidates — the active root, then the draining
  `prevRoot`, then, for an unanchored race winner, a late race loser's root (§7) — each reading only the
  stored state tagged with its own root (§4): stored skipped key → live chain of a known recv epoch
  (deriving-and-storing keys across any index gap, ≤200/epoch) → fresh epoch derivation for a candidate
  holding neither. Only the last rung under the active root moves the session's era (§4). When nothing
  opens, `DUPLICATE` outranks the rest (a re-serve also fails every other root's derivation, and must stay
  benign), but never stops the ladder early (ADR 2026-10.gcrd). Typed failures map to drop reasons:
  `RATCHET_NO_SESSION` / `RATCHET_EPOCH_GONE` / `DUPLICATE` (benign) / `BAD_HEADER` / `AEAD_FAIL`.
  All are delivery-local; the frame still relays and custodies (the no-throw contract of
  `onDeliver` holds — nothing in the v2 path throws out).

- **The unsigned door (v3, ADR 059).** `verifyInbound` admits exactly one frame shape without a
  signature — `chat`, `relay = false`, no group, addressed to us by a pinned sender other than us — and
  judges only the shape; the AEAD (whose AAD now binds the header, §4) is the authenticator. The rest is
  ordering: the unsigned check runs *before* the plaintext branch and *before* the exists-gate (an unsigned
  frame never takes that shortcut — it is a receipt oracle otherwise), a frame that opens must be a
  `CTL_RECEIPT` or it is refused *before* commit (a stripped-signature replay of a plain DM opens and must
  not deliver; the chain index is untouched, the signed copy lands later), and an open failure is counted
  but never fed to the reset heuristic. Drop reason `UNSIGNED_REFUSED` for every other empty-signature frame.

Persistence is atomic: the engine returns `(plaintext, StateDelta)` and the pipeline commits the
delta with the message row in one `withWriteTransaction`. A crash before commit re-processes cleanly on
the next re-serve (state unchanged, message absent). The send side mirrors this (commit the chain
advance + local row, then flood); a crash between commit and flood is just a chain hole the
skipped-key path absorbs.

## 7. Sessions: races, replacement, reset

**This section is the classical pairs' law, frozen** (ADR 2026-12.p57z). A pair in the session set (§11) runs none of
it. The post-quantum arms that only such a pair reaches (the kind rule and the remnant guard's kind clause, the lock,
F4, the owed downgrade reset, the kind-loss re-seals, and the `CTL_PQ_ROOT` re-root with relay-reroot's rules 1 and 2)
are deleted from the code; an arm a classical pair can reach stays, as it is (the knit-pair contract `session-set` §9,
revision 57; "What left with the session set" below). The section gets no new rule.

- **Both-initiate race.** Two unconfirmed roots meet. Winner (both sides compute it): the init
  whose *initiator* has the lexicographically smaller nodeId — deliberately not timestamp-based,
  since concurrent inits can carry identical `at`. The loser's root drains as `prevRoot` (48 h =
  2× custody TTL) so its in-flight epochs still open; numbering monotone, no collisions. They open
  read-only (§4): the winner never takes the loser's pre-adoption epoch as its DH base, and seals
  against the loser's SPK, init attached, until the loser answers under the winning root.
  A race resolved over one's own pending reset re-seals the whole unacked 24 h window (never filtered by its init's
  stamp): lost, always, whatever the previous-root slot holds, and a pending classical reset counts as §9 defines it
  (`lastResetSentAt > 0` and `≥ establishedAt`, so a restore's marked first contact too); won, only while that reset's
  drained root leaves the slot and no peer init is anchored (pqxdh revisions 37 and 40). A side that abandons a
  classical init of its own in a lost crossing also re-sends, under the root it now holds, the delivery receipts it
  sealed under that init.
- **What left with the session set** (the knit-pair contract `session-set` §9, revision 57). Every peer whose ML-DSA key
  is pinned, or whose v4 init has opened here, enters the set at its first signed frame carrying an init (§11 below,
  the contract's §1), so no
  v4 init and no locked peer's classical init meets this section. The kind rule (a post-quantum init beating a classical
  one whatever the ids) and the remnant guard's kind clause, the downgrade lock, F4's read of a locked peer's refused
  reset's follow-ups, the owed downgrade reset with its one-off `pqkeys` wants, and the `CTL_PQ_ROOT` re-root (ctl 14 is
  never sent, and on receipt it is a no-op; revision 186) are gone from it. **F1 stays for classical pairs**: a reset of
  any cause toward a peer whose profile carries `CAP_PQ` abandons nothing (its classical case: a release phone's reset
  toward a debug phone whose profile shows `CAP_PQ`). It numbers its new epochs past **every epoch it still holds** for
  the peer (never re-minting a key the draining root's frames are sealed against) and keeps its receive state, since
  that peer may be locked and refuse the reset as a downgrade, and then keeps sealing on the root the reset replaced,
  against the epochs minted there. Toward any other peer a reset restarts at 1 and purges, as below. From a peer §1
  admits that holds no set rows, an init that reaches this section unsigned (or signed with its entry failed) opens
  under the roots held alone: at the idempotence anchor, or as the init that derived the draining `prevRoot`; it never
  establishes, races or replaces a session (revisions 58 and 60).
- **Init idempotence.** A session's resolved peer-init is remembered by its ephemeral key
  (`peerInitEphPub`). Re-served copies — which outlive the resolution by up to the custody TTL, and
  can carry a *newer* timestamp than the session they lost to — match the anchor and are treated as
  already-resolved, never as replacements.
- **Replacement.** A genuinely new init (`init.at > establishedAt`, unknown eph) from a confirmed
  peer means they lost state (wipe/reinstall): adopt the new root, archive the old to `prevRoot`,
  and **purge the peer's recv epochs + skipped keys** — their numbering restarts at 1. Old-era
  frames drain via `prevRoot` on chains tagged with it, whatever numbers the new era has reached, and
  the new era's frames never read them (§4, ADR 2026-10.gcrd); a frame whose root we no longer hold
  fails benignly — anything delivered pre-wipe is exists-gated anyway, and the reset re-seal (below)
  covers the undelivered. One carve-out (found by the randomized soak): a
  **confirmed initiator with no recorded peer-init anchor** (`peerInitEphPub == null` — we won a race
  without ever processing the loser's init) treats an init that *loses* the nodeId tiebreak as a
  stale race remnant, never a replacement — adopting it would defect to the losing root while the
  peer sits on the winning one, diverging permanently. Refused is not unread, though (ADR
  2026-09.pz9g): the remnant's own frame is the loser's opening DM, which can land *after* the
  post-adoption answers the winner confirmed on, and it is a real message. So on every return that
  refuses such an init, the loser's root is offered as a trailing **read-only** candidate — for a
  `pe = 0` frame, never adopted, and recording nothing (no anchor: a resetter's unflagged follow-up
  frames carry its reset init, and anchoring one would turn the flagged reset into an idempotent
  re-serve). `FLAG_RESET` never gets it: a reset is adopted or refused, never read. The state is also
  every session we initiated whose peer never sent an init, so a genuine wipe of the higher-id peer
  that re-initiates *without* the flag is read rather than refused, and recovers from the peer's side:
  our frames fail on it, its heuristic fires, and its flagged reset is exempt from this carve-out.
  Inbound replacements are additionally rate-limited (1/peer/h, the facade's `allowReplacement` gate).
- **Adopting a peer's init replays what it carried** (the relay-reroot contract's rule 4). When an open leaves the
  session anchored on a peer init it was not anchored on before — an establish, a replacement, a race lost or won (a
  won race anchors the loser's init), a reset; never a reclaim, which keeps its anchor — the receiver
  replays, from its own custody, that peer's frames addressed to it that have no message row and whose header carries
  that init's ephemeral, oldest first, through the ordinary inbound path, once per adoption. The case: a resetter's DM,
  sealed on its new init unflagged, reaches the receiver before the flagged frame while the receiver's
  incidental floor (an hour) refuses the unflagged init; it fails, was custodied first so no digest re-offers it, and
  nothing crossed, so nothing re-seals it. The scan selects by sender and recipient first and reads only those rows. A
  replayed frame applies its whole content, as a late live arrival would; only the adopting frame's era work (the
  init's answer, the re-seals or resets owed after a first open) is skipped, and that follows from the replayed open's
  own state change — it anchors and abandons nothing — never from the route it came by. The exists-gate and spent keys
  make it idempotent; a re-anchor of a root this side had left (ADR 2026-10.j67x) can apply a frame that already opened
  once more, at most one extra 24 h re-seal pass and seed flush, which is accepted. Custody's day on disk makes it survive a
  restart. A relay-only copy custody never held keeps
  its re-pull instead: one refused only by a floor stays unaccounted at the spool and is pulled again, once, at the next
  connected round once the floor ends or its init is adopted.
- **Reset request.** Trigger: ≥3 distinct undecryptable-v2 frame ids from a pinned peer
  (`RATCHET_NO_SESSION`/`RATCHET_EPOCH_GONE`/`RATCHET_AEAD_FAIL`, ADR 023), each from the era it would
  abandon (ADR 024/026) and, for `RATCHET_EPOCH_GONE`, not sealed against an epoch of ours that
  retention retired behind the peer's own progress — `pe ≥ 1`, below the lowest local epoch number
  still held and below `highestPeAcked` (ADR 2026-10.9wvr) — rate-limited to one per 6 h (persisted). The request is an ordinary v2 DM carrying a fresh init, `flags = RESET`, and
  `MessageContent.ctl = CTL_SESSION_RESET` — deliberately *not* a new frame type, which v1 relays
  would refuse to custody (`isCustodial` is a fixed list); as a chat frame it floods, custodies,
  and reaches an offline peer. The receiver (frame-signed, newer `init.at`) adopts per the
  replacement rules and **re-seals its still-unacked DMs from the last 24 h** under the fresh
  session (the `flushPendingFor` mechanics: fresh seal, original `id`/`sentAt` header), flooded
  live. Its reach is the routers it meets, not custody: every custody keeps the first bytes it
  stored under an id (the resetter's own included), and a relay drops an id it first saw inside
  its 10 min dedup window — for the DMs whose failures fired the reset, every relay between the
  pair. So the receiver **re-seals the same ids once more** 11 min later (the dedup window + 60 s),
  those still unacked only, once per reset; that pass records nothing and never re-arms, and a
  later reset replaces a pending one (ADR 2026-10.dmgw). A peer reachable live at neither pass
  is served only the originals by custody, so the receiver also **holds every re-seal for the link** (#434, ADR
  2026-10.dmgw's 2026-12-29 amendment): its newest re-seal of each DM (a copy under a session that moved never displacing
  one under the session that holds), byte for byte and persisted, sent point to point in
  custody's form (`relay` true, `ttl = hops`, so the addressee floods nothing) whenever that peer is linked and the copy is
  due — never sent on a link; or a link came up since its last send and that send is at least the 10 min dedup window
  old; or its back-off ran out, 11 min doubling per send to 3 h — until its DM is ticked or deleted, the session it was
  sealed under can no longer be sent on (a set peer's live or our own pending session; a classical peer's current root;
  a copy or a root with no tag keeps), 48 h past its envelope's `sentAt`, the peer is blocked or out of the set, or the
  bounds (400 a peer, 1,024 copies or 8 MiB overall). A peer that comes back only behind another phone still misses them.
  Between peers in the session set
  (the knit-pair contract `session-set` §6, revisions 68, 75 and 80) every re-seal instead takes a **fresh `sentAt`** (the
  sealer's clock, in the AAD and the envelope) whatever its age, as does a first send going out more than the 5 min skew
  from when the DM was written, and the original time rides sealed in `MessageContent.ot` (named `"ot"`, compact label 24); the receiver files and
  notifies a DM to it in its one-to-one thread by `ot`, clamped to the frame's `sentAt` plus the skew, while carriers and
  the ratchet read the frame's stamp. The set's re-seal has no window, goes in batches of the newest 50 released by a ✓✓,
  and gives each batch its own second pass. Classical pairs keep everything above unchanged. Control frames are never persisted, notified, or acked
  as messages (one exception: a reaction to a message you wrote notifies, after its commit, ADR 2026-10.59fu);
  inbound replacements are additionally rate-limited (1/peer/h). The resetter's session
  stays unconfirmed until it opens a frame the peer sealed under the new root: a dead-era frame drained
  under its `prevRoot` never confirms it (§4), so every frame it seals meanwhile carries the init, and
  a peer that has not yet seen the reset can adopt it from any of them. The peer answers each new init
  it opens with one sealed frame (`IntroSync`), because its re-seals reuse ids the resetter already
  holds and never reach the ratchet.
- **A second reset over our own keeps the root the first replaced** (ADR 2026-10.j67x). When the sender
  re-roots over its own reset, still unanswered and still draining the root it replaced, the new session's
  `prevRoot` is that drained root (with its `prevRootWeAreInitiator`), not the first reset's root: the peer
  is provably on the drained root, or drains it if it did adopt the first reset, while it may never have
  derived the first reset's. The cost is the first reset's era — an answer the peer sealed under it is
  lost — and the second reset is then adopted under the one-minute floor.
- **The replaced era's own init, from before the reset, is no race** (ADR 2026-10.j67x). An unconfirmed
  initiator that receives a peer init deriving its own `prevRoot` — the X3DH init that minted the root it
  replaced, `prevRoot` still inside its drain — on a frame stamped before its session began (the frame's
  `sentAt` more than `MAX_FUTURE_SKEW_MS` before its own `establishedAt`, the era gate's initiator rule, ADR
  026) reads the frame under that root, read-only, and never resolves it as a race. A frame stamped since is
  a peer still that root's unconfirmed initiator, which never heard our answer: it races as before (and a
  smaller-id peer wins it and keeps its root, so we adopt it), or neither side would ever confirm. The gate
  reads the peer's clock against ours, so it has two bounded edges: a peer clock slow by d > 5 min makes its
  live frames sealed soon after our reset look predating — read read-only, neither side confirms until d − 5
  min pass, within the 48 h drain, nothing lost — and a peer clock fast by d lets its stale frames from the
  d − 5 min before our reset race, as before this rule. A confirmed winner that later takes a race loser's
  own flagged reset as a replacement is #184. A re-root mints fresh state, so the old era's
  anchor (`peerInitEphPub`) is gone, and the old era's init-bearing frames still re-serve from custody (24 h)
  and from the drained root's spool scope (48 h, subscribed while our reset waits). Raced, a smaller-id peer
  would "win" and the resetter adopt the root it left while the peer adopts its reset. A peer reset that
  crossed ours carries a fresh ephemeral and derives a root of its own, so it still races. An init of an era
  *older* than `prevRoot` still races (no anchor survives for it); the next rule heals what that race costs.
- **A race loser re-adopts its own init when the peer answers it** (ADR 2026-10.4mjm, #189). The loser of a
  both-initiate race records, beside the `prevRoot` it keeps, that the root is its own init abandoned unconfirmed:
  that init's own `establishedAt` (its own clock), taken before the adoption overwrites it with the winner's `at`.
  Only the race-loser adoption sets it; every other change of `prevRoot` — a replacement, a race won, the drain's
  expiry, the sender's own reset — clears it, so a root that was confirmed and later replaced never qualifies. When a
  frame opens under that `prevRoot`, sealed by the peer **as responder** and stamped (`sentAt`, the peer's clock) more
  than `MAX_FUTURE_SKEW_MS` after the winning init's `at` (the peer's clock too), the loser moves back: that root
  becomes active, held as its confirmed initiator with its own `establishedAt` restored; the root it had adopted drains
  as `prevRoot` for a fresh 48 h; the peer-init anchor stays the winning init's, so its re-serves stay inert; the DH
  base and `highestPeAcked` restart and the frame sets them; the send chain restarts with a new epoch (numbering stays
  monotone); and every receive chain and skipped key but the reclaimed root's is dropped. The judgement holds on every
  rung of the ladder (§6), not only a fresh derivation, and a frame with no `sentAt` never qualifies. Only a peer that
  adopted the loser's init can seal under it as responder — a race winner never seals under the loser's root — so a
  correctly ordered winner never triggers it, and the rule needs nothing from the peer: it is one-sided. The stamp
  check keeps out a frame the peer sealed under the loser's init before it left it for the root the loser then lost to
  (a restore's reset, say), which would put the pair on two roots. This is the one place a frame opened under a
  non-active root moves the era (§4): the same step makes that root the active one. Unhealed: a restored side
  already confirmed on its reset when the old init arrives, with the peer's clock ahead by more than the
  race-to-restore gap, adopts the init as a replacement, and the pair reads each other read-only for up to 48 h
  until a reset heals it; and a peer clock stepped back across its own restore can make an old frame look fresh,
  healed by the reset heuristic as before this rule. The stamp check is also weak against a re-served *old* winning
  init: with two restores of the peer inside custody's window, a frame it sealed after that old init but before its
  own later reset counts as fresh and moves the loser onto a root the peer has since left — until the peer's flagged
  reset is adopted, minutes to an hour.
- **A reset the peer would refuse is never sent** (ADR 2026-09.qerd). The receiver adopts a flagged init
  only a minute after the last replacement it adopted from this peer, and a build before ADR 2026-11.sfms
  drops a refused one as a `DUPLICATE` (one since holds it and re-opens it, below); the sender has meanwhile purged the root the receiver is still on, and its own heuristic is
  floored for six hours. So the sender looks at the session it holds first. Over its **own init, still
  unconfirmed, against the peer's current prekey** it never mints a second root: a plain one (a first
  send's) is *marked* — the `CTL_SESSION_RESET` sealed under it, v2, `flags = RESET` on a header that still
  carries the same init, so the peer resolves it idempotently or adopts it under the reset floor, and the
  recovery runs the same (it keys on the ctl, not on a purge) — and one that already is a reset is declined
  for a minute, then re-rooted. Toward a peer it is ready toward (ADR 2026-11.d97g; pqxdh contract §7, revision 37)
  its own pending init is judged first, ahead of the restore rule below, in this order: one naming a prekey the peer
  has superseded (its `pkid`, or a post-quantum init's `kpkid`) is re-rooted at once; over its own pending classical
  reset still inside the minute, a reset of any cause is declined until the minute passes;
  and any other classical init is re-rooted v4, never marked, so a restore's marker never goes under a classical init
  toward a ready peer. When the heuristic asks, over its own init **confirmed under a minute ago**
  it declines: the unreadable frames prove the peer held another session, so taking the init was a
  replacement that started its floor, no later than it sealed the answer (a reset asked for on demand goes
  out — on first contact the peer established, which starts no floor). The first start after a **backup restore**, whose
  ratchet tables came back empty, resets every peer a session was wiped with (DM threads and the other
  members of every group) and treats any session it finds as made since the wipe: the marker under it,
  confirmed or not, or nothing when a reset already went. `IntroSync` answers a marked init once more even if
  it answered the same init unmarked, since the marked frame may be the one the peer adopted. The group seed
  re-send floor counts only seeds sealed under the root held now, so the forced flush a reset triggers is
  never refused by a seed that went out under the root it replaced (`GROUP_FORWARD_SECRECY.md` §3).
  **An init the peer took as a replacement starts its floor too** (2026-11-01 amendment to qerd, #251). When
  the sender's own init is answered, it records `replacedAt` (in memory, its own clock) if the peer replaced a
  session to take it: the init was a reset or a marker (`lastResetSentAt > 0` and `≥ establishedAt`), the
  answer moved the sender back onto its own init (rule C, ADR 2026-10.4mjm), or the sender had resolved the
  peer's own init and won that race (`peerInitEphPub` set). For a minute from `replacedAt` it declines every
  reset but the restore's (`AFTER_WIPE`), whatever its role is by then; the heuristic's decline above keeps
  its own wording where both apply. A first contact the peer *established* records nothing, so an on-demand
  reset right after one still goes out. A restart forgets `replacedAt`.
- **A reset the floor refuses is held and re-opened when the floor ends** (ADR 2026-11.sfms). The sender
  cannot see the receiver's floor, which runs from the receiver's adoption: a reset delayed in custody or the
  spool, a race the receiver lost unseen, a restart that forgot `replacedAt`, or an older build can still
  land inside it. A `FLAG_RESET` init refused **by that floor alone** (newer `at`, an ephemeral never
  resolved, the named signed prekey held) whose frame opens under nothing, and whose X3DH root
  (`respond(init)`) is none the receiver holds — not the active root, not `prevRoot` (live or past its
  drain), not a race's other root — is `RESET_FLOORED`: a verdict that outranks `DUPLICATE`, because a
  flagged init is adopted or refused and never read, so its frame was never opened and its `se = 1 n = 0`
  is no consumed index. An init that derives a root the receiver holds is an era it took and left (its own
  re-root dropped the anchor) and keeps the ladder's verdict; re-opening it would adopt a root the peer has
  left. `RESET_FLOORED` is never reset evidence. The receiver holds the signed frame whole, one per peer, the
  newest by `sentAt` winning, with a count of the peer's root changes at the time; any root change since —
  an adoption from that peer, a race, its own re-root — drops it. While held, a frame from that peer that
  fails to open while carrying the held init's ephemeral (the resetter's follow-ups, sealed under the reset)
  is not reset evidence. Once the floor is open, on the receiver's 60 s tick, the frame is re-delivered as
  received (verified again, outside dedup and custody). Adopted — the session anchored on that ephemeral —
  it runs the reset's recovery and the answer that confirms the resetter, and the receiver replays, oldest
  first, the resetter's ratchet DMs to it still in its custody with no message row whose header carries that
  init. A re-open that floors again holds again, so there is at most one re-open per floor. The hold is in
  memory: a restart drops it, with the floor it waited on.

## 8. Export API (for the internet relay plane — consumer spec'd)

```
pairwiseRoot = HKDF(sessionRoot, salt = 0*32, info = "knit/dm/v2/export/root", 32)   // symmetric
epochSeal    = HKDF(epochExport, salt = 0*32, info = "knit/dm/v2/export/epoch", 32)  // rotates per epoch
```

`pairwiseRoot` is what the spool plane derives DM scope ids and seal keys from — the consumer shape
is now pinned by `docs/SPOOL_PROTOCOL.md` §3 (`ScopeCrypto` implements it; still no runtime caller
until the client plane ships). `epochSeal` stays API-only: the spool spec's v1 outer seal is
deliberately scope-static (its §4.2 records why per-epoch seal keys deadlock on fresh epochs), and
this surface is reserved for the registered `sealv = 2` epoch-keyed extension. Epoch secrets are
pairwise-shared per (direction, epoch) — the receiver derives the same `epochSecret` to decrypt —
so either side could compute the other's seal keys for a scope when that extension lands.

**Which sessions export** (ADR 019, ADR 032, ADR 2026-10.j67x; the consumer's rules are
`docs/SPOOL_PROTOCOL.md` C-3.1-4 and C-3.1-5). The relay plane is handed `pairwiseRoot` of the active root
and, while its 48 h drain is open, of `prevRoot`, for:

- every **confirmed** session; and
- one unconfirmed kind: **our own reset, still unanswered, over a root it replaced** — `weAreInitiator`, not
  `confirmed`, `prevRoot` present, and `lastResetSentAt == establishedAt` (the reset's re-root stamps both with
  the same clock reading; a plain first-send init leaves `lastResetSentAt = 0`, and a reset *marked* under a
  plain init stamps it later). The export then also names that reset's init ephemeral (`initEphPub`), which is
  how the plane tells the reset frame apart from the other frames of the session that carry the same init:
  the flagged one, and only it, may be sealed into the drained root's scope, the one the peer is still on. It
  holds only while `prevRoot` is inside its drain window, and ends when the session confirms (the answer
  clears `initEphPub`) or the session is lost to a race (the winner's root is adopted, confirmed). After a
  race we won it stands, with the loser's root in the `prevRoot` slot — the root that peer is on until it
  adopts ours.

Every other unconfirmed session exports nothing: a first-contact init (the spool spec's pair scope, its
§3.5, carries it), and a reset that replaced no root (a restore's, or one toward a peer we never held a session with). A
change to what a session exports is an event the plane re-derives on, our own reset and its answer included.

One confirmed kind exports nothing either (ADR 2026-11.sc3w, #290 for intros): a session the **peer** started that we
have **never sealed on** (`!weAreInitiator && sendEpoch == 0`, `RatchetSessions.neverSealed`) while the peer's DM is not
accepted. Anyone who pinned our profile can make us hold one by sending an init, so it buys no scope until the user adds
them or we seal anything to them (a ✓✓ included). `sendEpoch` only rises, so a peer we have revealed ourselves to keeps
its scope across its resets. Acceptance is read outside the ratchet lock; its change is reported as a root change
(`exportPolicyChanged`), as is the first seal on such a session.

## 9. Security claim (honest, epoch-granular)

Full compromise of a device at time T exposes, per DM conversation:

1. **Stored plaintext history** (`messages`, SQLCipher at rest) — outside the crypto scheme's
   scope, as in every E2E messenger.
2. **Recorded ciphertext of epochs whose DH is still computable from retained material**: epochs
   whose own-side priv is still in `ratchet_local_epochs` (deleted at superseded + peer-acked +
   48 h, held past that while a replaced root drains as `prevRoot` — every epoch of the live root is
   younger than the drain, so only epochs of replaced roots are held longer, and today not only
   `prevRoot`'s: every older root's too, so resets back to back re-arm the drain and hold them up to the
   16-row cap or the 30 d hard cap; ≤16 per peer; 30 d hard cap), plus init-epoch traffic sealed against a retained SPK
   (≤ ~35 d).
3. **Future traffic until both sides complete one fresh epoch each** after the attacker loses live
   access (round-trip healing).

Identity-file-only compromise (no DB) exposes only slice 2's init-epoch portion. Anything beyond
the retention horizons is irrecoverable — that is the forward-secrecy guarantee.

Non-goals: per-message PFS; one-time prekeys; deniability changes (frames stay Ed25519-signed, as
v1); hiding DM routing metadata (`recipientId` and epoch metadata remain visible to relays, as
today); group/broadcast coverage (separate designs).

## 10. Constants (convergence-relevant ones mirror custody's — change together or not at all)

| Constant | Value | Tied to |
|---|---|---|
| `MAX_EPOCH_MESSAGES` | 200 | per-sender custody quota |
| `MAX_EPOCH_NUMBER` | 2^24 | header sanity ceiling (unreachable by a real conversation) |
| `MAX_EPOCH_JUMP` | 1024 | per-adoption epoch jump bound, once anchored |
| `MAX_EPOCH_AGE_MS` | 24 h | custody TTL |
| `PREV_ROOT_TTL_MS` | 48 h | 2× custody TTL; restarts on each re-root over our own pending reset, which keeps the drained root (§7) — uncapped on purpose: the peer may still be on it, and the reset floors bound the chain; while it runs, the local-epoch sweep's acked rule pauses for every replaced root's epochs (§9, item 2) |
| recv-epoch / skipped-key sweep | 48 h after last use | 2× custody TTL |
| skipped keys | ≤200/epoch; ≤600 per root tag and ≤2,400 per peer as stored, oldest first; ≤4,000 across the table at the sweep, largest peer first (ADR 2026-12.p57z) | epoch cap; DoS bound; no honest session (one root tag) loses a key it may still need within 48 h, and a flooding peer is evicted before any other |
| receive chains | ≤1,024 per root tag, least recently used first (ADR 2026-12.p57z) | `MAX_EPOCH_JUMP`'s bound per session |
| local epoch privs | superseded+acked+48 h; keep newest 3; ≤16/peer; 30 d hard | the PFS window |
| SPK rotation / retention | 7 d / current + 4 | initiation-lateness window |
| reset trigger / outbound rate / inbound rate | 3 distinct ids / 6 h / 1 h | abuse + loop bounds |
| reset re-seal second pass | 11 min after the first | router dedup window + 60 s |

## 11. The session set (ADR 2026-12.p57z)

The law for a pair in the set (its gate below) is the knit-pair contract `session-set`; this section is its map.

- **Who runs it** (contract §1): a phone whose own post-quantum is on, toward a peer whose ML-DSA key is pinned here
  or a v4 init of whose has opened here. Membership is durable, so a pair never leaves the set. Every other pair runs §7.
- **A session** (§2) is one init. Its id is root-derived (`SessionId.ofRootTag`), and its alias hashes the init's
  ephemeral (`SessionId.ofEphemeral`). A phone holds up to the cap of them per peer; a frame opens under any it
  holds, by trial (§4).
- **Adding** (§3) never destroys another session. **The send session** (§5) is recomputed from the set at each
  seal, never stored: a standing declaration is the only candidate; otherwise post-quantum before classical, live
  before pending, then the smallest id (pending only when its init names the peer's current prekeys).
- **Only a declared loss retires a session** (§6), making it receive-only: a v4 init with
  `FLAG_RESET` and `CTL_SESSION_RESET`, every frame of it flagged while its init rides. Hearing one re-seals every
  unacked DM under the send session, in batches the peer's ✓✓ gates. A session becoming live with no run of its own
  arms one run a minute on (revision 167).
- **Only age or the cap drops a session** (§7). **One clock per rule** (§8): no rule compares this phone's clock
  with the peer's.
- **Entering** (§10) migrates a §7 row into the set; a state loss marked at entry makes our own unconfirmed reset the
  declared session (revisions 41 and 47).
- **Entry by durable evidence** (§1, revisions 57, 58 and 60): a peer §1 admits with no set rows yet — its ML-DSA key
  pinned here, or its §7 row holding a v4 root the peer started (our own v4 root and a draining previous root don't
  count) — enters at its first signed frame that carries an init of any kind, in that frame's unit and before §3 judges
  it, and at its first signed v1 DM dated at or after the pin less the skew allowance. Entry commits with the frame's
  verdict, a failure's step included; only a duplicate blocks it. A locked peer's signed classical init enters and
  steps the lock whatever its date (revision 191): a frame already opened is a duplicate and enters nothing, and the
  6 h floor and the 48 h per-init-id record allow one declaration per kept peer. So no classical init from such a peer meets §7: the lock and its declaration are the set's. An
  unsigned frame never enters, and from such a peer its init opens in §7 under the roots held alone (at the anchor, or
  as the init that derived the draining previous root), never racing or replacing one; for classical pairs §7 is
  unchanged. A pinned stranger's classical init still adds and its v1 DM still opens. With it §9 deleted from §7 the
  kind rule, the lock, F4, the owed downgrade reset and its one-off wants; F1's `CAP_PQ` term, the race re-seal and
  remnant, F3, sfms, qerd, j67x, rule C and the era gates stay for classical pairs.
- **The group-only budget** (pqxdh revision 16; revisions 189 and 190): at most 4 lock declarations an hour toward peers
  kept only through a group's roster, all together. The lock's step records the owed declaration and its 6 h floor and
  takes no token; whichever seal carries the declaration checks the budget inside its unit and takes the token once
  that unit commits. With the budget empty the seal goes out unflagged, as with no debt, and the debt stays owed until a
  token is free; it is dropped when the peer leaves the keep set. Any other debt mints whatever the budget.
  - **Only a lock declaration's mint draws a token** (revision 192): a standing's mint, a state loss's or the user's
    on-demand reset draws none, even when it also covers a lock's debt.
  - **The periodic pass mints owed declarations oldest first** (revisions 192 and 193): by floor stamp, then by peer
    id, a debt with no stamp (an unstamped state loss) first, so in that pass a new debt queues behind an older one
    whatever its cause. A trigger (a link coming up, a fresh pin, a group accept) may mint its peer's debt at once, out
    of that order. A known limit: a fork with many roster-only identities can time its link-ups to take each hour's
    tokens ahead of an honest peer's older lock debt, delaying it, which is no worse than before revision 189.
  - A port may make the budget exact rather than take the token after commit: Android reserves it inside the unit and
    spends it at commit, so two units never mint on one token. Revision 190's overshoot bound stands as the limit.
- **The relay** (§11): each held session exports its own DM scope (`docs/SPOOL_PROTOCOL.md` §3.1).
  - **The copy count** bounds each own frame per relay to 4 places and 8 pushes; a refund, once per 6 h floor, resets the
    pushes and frees one place for its session's scope. **A run inside that floor** (revisions 196 to 198 and 201) takes
    no refund, but names its session as owed: while the floor runs, every re-seal toward the peer sealed under it is
    recorded with its id and signature at seal time, whatever path sealed it. Those entries, and no others, take the
    session's scope as their freed place, kept for a recorded copy until the floor ends, and a recorded copy, held or
    carried by custody (never an original), may take one push past the 8 there, once per owed session, until then; a
    floor grants an entry at most 4 such places and 4 such pushes (revisions 204 and 205, `docs/SPOOL_PROTOCOL.md`
    C-3.1-8); a run past them leaves its refund cause pending, so the floor's end refunds it (revision 206), taken by the next 60 s pass itself with no re-seal (revision 207). So a DM
    unacked across two losses within 6 h no longer runs out of places or pushes on a relay. A DM can still run out of
    places after crossing declarations and another loss (§13).
  - **The radio half** (#434, ADR 2026-10.dmgw's 2026-12-29 amendment): custody keeps the first bytes under an id, so a
    peer that neither live pass reaches gets only the original over radio, which it can't open after the loss. Every
    re-seal is therefore held for the link and sent point to point when the peer next links, as §7 says for every pair;
    a set peer's copy is kept only while the session it was sealed under is live or our own pending one, since a copy
    under a session that went receive-only on a heard loss can't open at the peer and counts toward another declared
    loss there. A peer that comes back only behind another phone, never linked to us nor on a relay, still misses it.
- **What it leaves** is §13. The trace vectors are `vectors/session-set-v1.json`.
