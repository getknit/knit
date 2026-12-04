---
id: "2026-11.d97g"
slug: post-quantum-key-agreement-ships-additively-and-the-wire-break-makes-it-mandator
title: "post-quantum key agreement ships additively and the wire break makes it mandatory"
date: 2026-11-30
topics: [crypto, wire, security, pfs, identity, interop]
---

# ADR 2026-11.d97g — post-quantum key agreement ships additively and the wire break makes it mandatory

Status: Proposed (2026-11-30, amended 2026-12-04: ML-KEM-1024 and ML-DSA-87 after NSA's PP-26-4956; the amendment at
the end). A plan for the maintainer to accept, amend or reject. It records research and a design only: no code, wire
byte, vector or dependency changed with it. If accepted it amends ADR 059's 2026-08-29 amendment
("Rejected on the mesh's terms: post-quantum KEM material") and the matching "Rejected outright for the mesh" line in
`.agents/memory/roadmap.md`. Phases 1 and 3 below are additive under `docs/WIRE_COMPAT.md`; Phase 2 is parked as
item 17 of `docs/NEXT_WIRE_BREAK.md`. The implementation is the crypto plane's (`crypto-owner`, reviewed by
`crypto-reviewer` and `security-reviewer`), and every wire change is a paired change with knit-ios.

**Why now.** NIST IR 8547 was published final on 2026-10-27: every quantum-vulnerable public-key scheme (ECDH, EdDSA,
ECDSA, RSA) is deprecated after 2030 and disallowed after 2035. The deadline that matters for Knit is earlier than
either. An adversary who records ciphertext today decrypts it the day a cryptographically relevant quantum computer
(CRQC) exists — harvest now, decrypt later — and Knit is an unusually easy target for that adversary: flooding and
custody hand every DM's ciphertext to strangers' phones for 24 h (`ForwardRepository.DEFAULT_TTL_MS`), spools keep it
for 48 h, and the LoRa compact DM is on the open air for kilometres. Every confidentiality path in the stack ends at
X25519.

**What changed by 2026-12-04.** NSA's advisory PP-26-4956, "Immediate Actions to Push Toward Post-Quantum" (December
2026), has its inventory step flag "elliptic curves other than P-384 or P-521 for ECDH or ECDSA, EdDSA": X25519 and
Ed25519 among them. Its CNSA 2.0 table names ML-KEM-1024 and ML-DSA-87 for every use, and it points hybrid TLS 1.3 key
exchange at RFC 10024. A joint ONCD, NSA and CISA statement the same week says the discoveries AI companies disclosed
"do not present an immediate and widespread threat". Anthropic's lattice papers (2026-11-30) give an asymptotic quantum
attack on Module-LWE and Module-SIS, the problems under ML-KEM and ML-DSA. Reviewers judge it impractical against the
standard parameter sets and advise the higher levels. Whether the advisory's list signals a classical weakness in
X25519 or Ed25519 is unconfirmed; Cloudflare's CEO advised assuming anything on RSA or elliptic curves is affected.

**The premise it amends.** ADR 059 rejected PQ KEM material because "ML-KEM-768: 1184-B keys, 1088-B ciphertexts —
the profile alone becomes ~8 LoRa packets". The arithmetic was right ((432 + 1184) / 224 ≈ 7.2 parts at the ESP32
cap) but the path no longer exists: since ADR 2026-10.rp3s the LoRa plane airs only its user's own room posts, and
`LoraFramePolicy` (`mesh/lora/LoraFramePolicy.kt:8-18`) refuses the `profile`, every DM-form frame, seeds, resets and
intros. ADR 2026-10.x9fa's compact pair-sealed unicast carries LoRa DMs with no key material on air at all. What PQ
KEM material actually costs is the fast paths' three-part limit, measured below, not LoRa packets.

## The two adversaries

- **The recorder** stores ciphertext now and needs a CRQC only later. It defeats confidentiality retroactively, so
  every day before a PQ key agreement ships adds to what it will read. This is the urgent half, and the half Signal
  (PQXDH, 2023; SPQR, 2025), Apple (iMessage PQ3, 2024) and MLS (`draft-ietf-mls-pq-ciphersuites`, IETF Last Call
  ending 2026-12-03) have all moved on first.
- **The forger** needs a CRQC at the moment it forges. A signature made before one exists stays sound, so the deadline
  for authentication is the CRQC itself, not today. None of those three messengers ships a PQ identity signature yet;
  PQXDH's own spec says "authentication in PQXDH is not quantum-secure". The exception is a key that is trusted
  forever: Knit pins `PeerEntity.pubKey` immutably per node id, and a node id is a hash of the classical bundle, so a
  forger with a CRQC could impersonate any peer from its cleartext profile. Identity must therefore become migratable
  *before* a CRQC exists, which is what Phase 1's endorsement does.
- **A classical forger (2026-12-04, unconfirmed).** If Ed25519 is weaker today than believed, a forger needs no CRQC,
  and the immutable pin works against Knit. A forger who publishes a `pqkeys` frame for a victim before the victim does
  gets its own PQ key pinned, and the downgrade lock (1e) then refuses the real one for good. That is why 1e ships in
  the same `pqkeys` frame as 1a, not after it. It is also why a confirmed classical attack on Ed25519 or X25519 would
  bring Phase 2's enforcement forward instead of leaving it for an unscheduled break (open question 9).

## What is exposed today

An inventory of every public-key use, taken 2026-11-30 (paths under `app/src/main/java/app/getknit/knit/`):

| Use | Primitive | Protects | Recorder? | Fix |
| --- | --- | --- | --- | --- |
| Frame signature, `MessageCrypto.signRaw` / `verify`, on every flooded frame | Ed25519 (Tink) | Authenticity | No | Phase 2 agility; later a small PQ signature |
| Identity bundle, `PublicKeyBundle`, `ProfileContent.pubKey`; node id = 16 B of SHA-256 over it | X25519 + Ed25519 | Root of trust | X25519 half | Phase 1 endorsement, Phase 2 enforcement |
| Signed prekey, `PrekeyInfo` (rotates 7 d, `SPK_KEEP = 5`) | X25519, Ed25519-signed | X3DH base | Yes | Phase 1 KEM prekey |
| Scheme v1, `MessageCrypto` (still the live fallback) | HPKE DHKEM-X25519 | Content | Yes | Retire at the break (item 4) |
| X3DH, `RatchetCrypto.x3dh*` | 3 × X25519 | Session root | Yes | Phase 1a |
| Epoch ratchet, `RatchetHeader.ek` on every DM frame | X25519 | Content | Yes | Phase 1a (root) + Phase 3 (healing) |
| Group seeds and group roots, `CTL_GROUP_KEY` | Ride the DM ratchet | Content | Inherits | Inherits Phase 1a |
| Spool DM and group outer seals, `ScopeCrypto` from `exportRoot` | Ride the ratchet | Routing metadata | Inherits | Inherits Phase 1a |
| Spool pair scope, `ScopeCrypto.pairSecret` | Static-static X25519 | Bootstrap metadata | Yes | None possible (below) |
| LoRa compact DM, `LoraDirectSeal` | Static-static X25519, no FS | Content | Yes, off the air | Phase 1b |
| `LinkSeal` | Ephemeral X25519 | Link metadata | Yes, off the air | Phase 1c |
| `LinkProof`, `ContactCard`, badges, spool tickets, MeshCore bind | Ed25519 | Authenticity | No | Phase 2 agility |
| Device proof, share re-signing | ECDSA P-256 (AndroidKeyStore) | Issuer, APK | No | Platform |
| Spool / issuer / TURN transport, calls | TLS, DTLS-SRTP (libwebrtc) | Transport, voice | Yes | Phase 1d (not wire) |
| Meshtastic XEdDSA and PKI, MeshCore firmware | Firmware's | Third-party | Partly | Out of scope |

The symmetric layer stands: AES-256-GCM, HKDF-SHA256 and HMAC-SHA256 with 32-byte keys meet IR 8547's §4.1.3 bar,
and Grover does not touch an online tag forgery. Three thin margins showed up in the sweep:

- **The backup recovery key** is 30 decimal digits, about 99.7 bits, through plain HKDF with no slow KDF
  (`data/backup/BackupKeys.kt:15-27`), and the backup holds the identity privates. It is the weakest secret in the app
  under any adversary that can run Grover-style search over a harvested backup. Not a wire question.
- **The group id** is a 96-bit SHA-256 truncation (`data/message/Conversations.kt:223`): about 2^48 for a collision
  classically, where the attacker chooses both rosters.
- **The node id** is a 128-bit truncation (`identity/NodeId.kt:47-53`): second preimage 2^128 classically, about 2^64
  under Grover. It matters only for a peer not yet pinned.

## The size budgets

Measured 2026-11-30. Reference sizes: ML-KEM-768 ek 1184 / ct 1088; X-Wing ek 1216 / ct 1120; ML-DSA-44 pk 1312 /
sig 2420; ML-DSA-65 pk 1952 / sig 3309; FN-DSA-512 pk 897 / sig ~666 (FIPS 206 still in development). Added
2026-12-04: ML-KEM-1024 ek 1568 / ct 1568; ML-DSA-87 pk 2592 / sig 4627; SLH-DSA-SHA2-128s pk 32 / sig 7856.

| Plane or record | Cap today | What PQ material does |
| --- | --- | --- |
| Fast-frame parts, `FastFrameCodec.MAX_PARTS` | 3 parts: 753 B on Wi-Fi Aware, 696 B on a BLE side page | A ~1.6 kB profile or a pre-confirm DM leaves the fast path for links, custody and spool |
| Fast-frame signature, `FastFrameCodec.SIG_BYTES` | Exactly 64 B (`FastFrameCodec.kt:127`) | Any other width is unrepresentable: a format break |
| Steady-state DM | ✓✓ tick 221 B, 40-char DM 244 B (ADR 060) | Unchanged by Phase 1a: `ek` stays 32 B |
| Profile `signed`, `DEFAULT_MAX_PROFILE_SIGNED_BYTES` | 8,192 B (`ForwardRepository.kt:484`); largest honest profile 1,017 B | A KEM prekey fits; KEM + ML-DSA-87 identity is ~9 kB, which does not (~6.6 kB at ML-KEM-768 and ML-DSA-65) |
| Custody | 61,440 B `signed` per frame, 200 per sender | Fits |
| Link records, `LinkFraming` | 512 KiB per record; sealed ≤ 64 KiB | Fits |
| Link `KEY_SHARE` | Exactly 32 B (`LinkFraming.kt:129`) | A new tag, not a resized one |
| Link `PROOF` | Exactly 128 B (`LinkProof.kt:59`) | A new proof form |
| Contact card | `MAX_BYTES = 512` (`ContactCard.kt:44`); ~180–260 B | A 32-B key hash fits; a PQ key or signature does not |
| LoRa packet | 231 B (228 before `Ready`), one packet per room post or compact DM | No PQ key, ciphertext or signature fits; Phase 1b adds 0 B per packet |
| Spool | `maxBlob` 64 KiB; frame seal `pt = sig(64) ‖ signed` | Fits; the fixed 64 is a format question |

Compute is not a constraint: ML-KEM-768 keygen, encapsulation and decapsulation are each well under a millisecond on a
Cortex-A72, and ML-DSA signing and verifying likewise.

## Phase 1 — additive post-quantum confidentiality

### 1a. PQXDH for the DM ratchet, as scheme v4

- **A signed ML-KEM-1024 prekey** (ML-KEM-768 until the 2026-12-04 amendment) beside the X25519 one, rotating with it
  (7 d, five kept). It is published in a new
  frame type (working name `pqkeys`; a new `type` string with its own content class, flooded and custodied one per
  sender, a newer one replacing the older, served by `KeyExchange` the way a profile is). Keeping it out of
  `ProfileContent` keeps the profile at 432 B and inside every fast path; the profile, which every node needs before
  it processes any DM, stays cheap. The prekey carries a detached signature,
  `Ed25519(IK, "knit/dm/v4/pqspk" ‖ u32be(id) ‖ pub)`, for the same reason `PrekeyInfo` does (FSR §2.1).
- **A new capability bit** (the next free `Protocol.CAP_*`) on the profile says the phone reads v4. A sender seals v4
  only to a peer whose pinned profile carries the bit **and** whose pinned `pqkeys` prekey verified; otherwise it seals
  v3 as today. Holding the prekey is the gate, so a stale bit cannot strand a frame.
- **The new `EncEnvelope.v = 4`, not a v3 variant.** `RatchetInit` gains a nullable nested `PqInit { kpkid: Int,
  kct: bytes(1568) }`. A v3 build that ignored the field would derive the classical root, fail the AEAD and feed the
  reset heuristic; a new version makes it `UNKNOWN_ENVELOPE_VERSION` instead — dropped locally, still carried, since
  `canCarry` never reads `v` (WIRE_COMPAT rule 5). The v3 precedent (ADR 059) is the template: the AAD gains
  `"knit/dm/v4/hdr"` and binds `kpkid` and `SHA-256(kct)`, so a relabel or a swapped ciphertext fails the AEAD.
- **The root.** `sessionRoot = HKDF-SHA256(ikm = 0xFF*32 ‖ DH1 ‖ DH2 ‖ DH3 ‖ ss_kem, salt = 0*32,
  info = "knit/dm/v4/pqxdh", 32)`, with `ss_kem = ML-KEM-1024.Decaps(pqspk_priv, kct)`. Because every epoch secret is
  derived with `salt = sessionRoot` (FSR §4), a recorder who later breaks every X25519 key in the session — identity,
  prekey, ephemeral and every epoch `ek` — still lacks the root and reads nothing. One ciphertext on the first frames
  protects the whole session.
- **What rides where.** `kct` rides every frame until the session confirms, like the X25519 `eph` (`RatchetInit`
  attaches to every frame because custody guarantees holes). Those frames grow by ~1.6 kB and leave the fast paths;
  once confirmed, a DM is byte-for-byte the v3 size. LoRa is unaffected: no DM-form frame airs there.
- **Existing sessions** stay classical until they re-initiate. When both pinned profiles carry the bit and a session's
  root is classical, the pair re-roots through the existing replacement path (ADR 2026-09.pz9g's race rule: the
  smaller node id wins). **A classical init never replaces a PQ root** from a peer whose profile carries the bit:
  that is the downgrade an active attacker would try.
- **Groups need nothing of their own.** Seeds travel only under the DM ratchet (GFS §3), so a member's seed is PQ-safe
  exactly when the sender's session with that member is. A group is as strong as its weakest pairwise session, and a
  group pinned at v1 by a pre-ratchet member stays classical until item 4 retires v1.
- **The spool inherits.** DM scopes derive from `RatchetCrypto.exportRoot` and group scopes from the shared group root
  gossiped on `CTL_GROUP_KEY`; both re-mint with a re-root, as a replacement already makes them.

### 1b. A post-quantum pair secret for the LoRa compact DM

`LoraDirectSeal` keys every packet from the static `X25519(IK_a, IK_b)` (ADR 2026-10.x9fa), so a recorder with a LoRa
receiver and, later, a CRQC reads every compact DM, and this is message content, not metadata. The fix costs no air:

- The pair's smaller node id mints a random 32-B `pqPair` and sends it in a new ctl inside the PQ-rooted v4 session,
  kept in an outbox and acked the way `group_key_sends` keeps seeds (GFS §7).
- The pair keys become `HKDF(X25519(IK_a, IK_b) ‖ pqPair, …)` under new labels. Until both sides hold `pqPair`, the
  index holds both key sets; the `pairTag` differs per key, so the receiver finds the right one and the AEAD decides.
- Deriving the pair key from `exportRoot` instead was considered and set aside: a replacement changes the root, and
  two sides mid-race would disagree about which key a packet used.

### 1c. A post-quantum link key share

ADR 2026-11.8mhs's `KEY_SHARE` is exactly 32 B, so a hybrid share is a new tag pair behind a new advert flag and SSI
bit, the way 8mhs itself shipped: the dialer sends an X-Wing encapsulation key (1216 B), the responder answers with
the ciphertext (1120 B), and `LinkSeal`'s keys come from the X-Wing shared secret and the transcript. The proof gains a
form whose label binds the hashes of both. L2CAP and NDP have the room; the cost is ~2.3 kB per handshake, about 1.1 s
at Coded PHY's 2.1 KB/s. The link seal protects metadata and the plaintext room from a radio recorder, not DM content,
so this ranks after 1a and 1b.

### 1d. Transport TLS, calls and the backup key

None of these is a wire change:

- **TLS to the spool, the issuer and TURN:** offer `X25519MLKEM768`, a hybrid of the kind PP-26-4956 points at RFC
  10024 for. Conscrypt 2.7 and later make it the client
  default; the spool's JDK 21 cannot, so its TLS terminates at a proxy that can.
- **Calls:** DTLS-SRTP's key exchange is libwebrtc's to upgrade. The call setup already rides the ratchet sealed
  (`CallPayload`), so a media key exported from a v4 session is the fallback if upstream stalls.
- **The backup recovery key:** raise it to at least 128 bits (39 digits) or stretch it with Argon2id, under a new
  `docs/BACKUP_FORMAT.md` version. Independent of everything else here, and worth doing first.

### 1e. Endorse a post-quantum identity now, enforce it at the break

- **An ML-DSA identity key** rides the `pqkeys` frame. One ML-DSA signature covers the frame's content — the node id,
  both classical keys and the KEM prekey — so it proves possession of the PQ key and signs the prekey at once; the
  frame's Ed25519 signature endorses the PQ key from the classical side. Each side signs the other's key, so nobody can
  claim a PQ key they do not hold.
- **The pin is immutable per node id**, like `PeerEntity.pubKey`. An Ed25519 endorsement made before a CRQC exists is
  sound, so every peer that pins early keeps a post-quantum trust anchor after one does, and the node id never has to
  change.
- **The downgrade lock.** Once a peer's PQ key or capability bit is pinned, a newer profile or `pqkeys` frame cannot
  clear it. This inverts FSR §2.1's rule that `prekey = null` clears the X25519 prekey pin, and it is what stops a
  future forger from talking a pinned peer back to v3.
- **What people see.** A safety number v2 that covers the PQ key, and a contact card field `pq: bstr(32)`, the
  SHA-256 of the PQ identity key (additive; fits the 512-B cap). A card scanned in person is authenticated by the
  channel, so the hash is enough.
- **The algorithm is ML-DSA-87** (pk 2592 B, sig 4627 B; ML-DSA-65 until the 2026-12-04 amendment). Both CryptoKit
  (MLDSA65/87, Secure Enclave capable) and Android 17's Keystore (ML-DSA-65/87 in the TEE) offer it, and it is CNSA
  2.0's set. ML-DSA-44 is smaller but neither platform has it, and FN-DSA is not yet a FIPS. SLH-DSA is the
  alternative (open question 3). The signature goes on the weekly `pqkeys` frame only, never on every frame.
- **Size.** KEM prekey 1568 + ML-DSA pk 2592 + ML-DSA sig 4627 + framing is about 9 kB: links, custody and spool
  only, one per sender per rotation. It no longer fits the 8,192-B profile cap, so open question 1 now points to the
  separate frame.

## Phase 2 — at the wire break

Parked as item 17 of `docs/NEXT_WIRE_BREAK.md`. A break already partitions every build that lacks Phase 1, which is
the precondition for making it mandatory:

- **Require PQ.** Refuse a profile without the bit and a `pqkeys` frame without an ML-DSA identity; retire v1
  (item 4) and the classical DM forms v2 and v3, both directions. The PQ pin becomes the trust anchor; the per-frame
  Ed25519 signature stays, as relay and custody anti-abuse, not as the end-to-end authenticator.
- **Make every signature and key width an (algorithm, length) pair:** `FastFrameCodec.SIG_BYTES`, the spool frame
  seal's `sig(64) ‖ signed` (a new frame `sealv`), `LinkProof.PAYLOAD_BYTES`, `ContactCard`'s 64-B `pk`,
  `ScopeCrypto.SIG_BYTES`, the ticket's `sig`, `PublicKeyBundle.RAW_KEY_BYTES`. Then a small PQ per-frame signature,
  when one is standardised, is additive rather than another break.
- **Seal what only the flood signature authenticates.** `groupupdate` and `groupleave` are signed cleartext, so a
  forger with a CRQC could remove a member; item 11 moves the roster into sealed content.
- **Keep the node id** (open question 7). Re-minting it as a hash of both keys would invalidate every pin, group id,
  scope, badge `sub` and MeshCore bind, and buy only post-quantum self-certification for a peer never pinned.

## Phase 3 — post-quantum healing

`sessionRoot` is static by design: custody guarantees holes, so a chained root would wedge (FSR §4). Phase 1a
therefore defeats the recorder but not a CRQC holder who once stole a session root from a device: each later epoch
mixes only X25519 into that root. Signal's SPQR heals this by spreading ML-KEM chunks across messages under an erasure
code, which assumes enough of an epoch's messages arrive; Knit's rule is that every frame fully describes its own
epoch, and a frame that needed its siblings' chunks would break it.

The Knit-shaped equivalent is a **PQ generation**:

- A KEM exchange travels as an acked ctl DM pair, kept in an outbox like `group_key_sends`: one side sends a fresh
  ML-KEM encapsulation key, the other answers with the ciphertext.
- Generation `k`'s root is `HKDF(ss_k, salt = sessionRoot, info = "knit/dm/v4/pqgen" ‖ u32be(k))`. Each epoch names the
  generation it mixes in a header varint and derives its secret under that root.
- A side seals under generation `k` only once it knows the peer holds it, so a hole never strands a frame; a peer that
  lost a generation (a wipe) is the reset path's, as today.
- Cadence is open; Apple's PQ3 rekeys about every 50 messages and at least every 7 days, and the prekey rotation is a
  natural clock. Each rekey costs ~2.3 kB per pair on the planes with room.

It is additive (a v4 header field and new ctl values), and it should wait until 1a has run in the field.

## What was ruled out

- **A PQ signature on every frame.** ML-DSA-44 adds 2.4 kB and Falcon-512 0.6 kB, and the fixed 64-B fast-frame field
  refuses both. Even Falcon turns a one-packet room post into four LoRa parts (refused as too big, ML-DSA-44 makes it
  twelve) and a 221-B ✓✓ tick into 823 B, which leaves Wi-Fi Aware. The candidates that would fit (SQIsign-I 200 B, MAYO2 239 B, UOV 96 B with a 66 KB key) are
  in NIST's third signature round, announced 2026-05-14, and none will be a FIPS before about 2029.
- **A KEM ciphertext per epoch in the ratchet header.** `ek` rides every frame because of holes (FSR §4), so the
  ciphertext would too: +1568 B on every DM at ML-KEM-1024 (+1088 B at 768).
- **SPQR's chunked braid as is,** for the self-describing-frame reason above.
- **A pure ML-KEM key agreement.** Every deployment (PQXDH, PQ3, X-Wing, MLS) keeps X25519 beside it, and IR 8547
  approves a hybrid when one input is approved; a flaw found in ML-KEM later must not cost confidentiality outright.
- **ML-KEM-512** (~300 B smaller each way): CryptoKit does not offer it, and it is category 1.
- **ML-KEM-768 for the session root** (the 2026-11-30 choice, 384 B smaller in the key and 480 B in the ciphertext).
  Moved to ML-KEM-1024 on 2026-12-04: it is CNSA 2.0's set, the lattice papers' reviewers advise the higher level, and
  Apple's PQ3 already uses Kyber-1024 for first contact and Kyber-768 only for rekeys. 1c's X-Wing stays at 768, since
  X-Wing has no other size and the link seal protects metadata.
- **Swapping X25519 for P-384,** PP-26-4956's interim curve. It is a wire break for a move from one classical curve to
  another, and the hybrid's ML-KEM half already covers a curve weakness for confidentiality.
- **A post-quantum spool pair scope.** The pair scope exists before any message is exchanged, which needs a
  non-interactive key agreement; a KEM cannot be one (RFC 9958 §9.1), and the PQ candidates that can (CSIDH-class) are
  slow and contested. It protects bootstrap routing metadata only (SPOOL_PROTOCOL §3.5) and stays classical, stated.
- **Waiting for the break to do all of it.** The break is unscheduled, and every day before Phase 1 is traffic the
  recorder keeps.

## Platforms and libraries

Checked 2026-11-30:

- **Android, minSdk 29.** Tink 1.24.0 ships X-Wing HPKE natively on Android 17, or on Android 12+ with SDK extensions 22,
  and ML-DSA and SLH-DSA only with Conscrypt installed as a JCE provider; no standalone ML-KEM key type was found.
  Android 10 and 11 therefore need a bundled implementation: `conscrypt-android` (native, 16 KB aligned since 2.6.0;
  its effect on F-Droid's byte-reproducible build, `.agents/context/distribution.md`, is to be checked) or
  BouncyCastle's lightweight API (pure Java, used directly rather than as a provider, avoiding the platform's own
  "BC"). Either is a new dependency, so the `upgrade-notes` skill runs first.
- **iOS, deployment target iOS 18.** swift-crypto 5.0.0 re-exports CryptoKit on Apple platforms, which has MLKEM768/1024,
  `XWingMLKEM768X25519` and MLDSA65/87 from iOS 26 only. Phase 1 needs nothing more: the capability bit is per device,
  so an iOS 18–25 phone simply does not set it. Phase 2 makes it mandatory, so the target rises to iOS 26 or the port
  vendors an implementation. CryptoKit's X-Wing followed draft -06; the draft is now -11, so byte compatibility is pinned
  by vectors before 1c relies on it.
- **knit-spool.** Frames are opaque to it; only the Ed25519 tickets (lifetime ≤ 48 h) would ever need a PQ issuer key,
  and JDK 21 has no ML-DSA. Low priority.
- **Vectors.** v4 inits, `pqkeys` frames and the new link records join `vectors/keyed-v1.json` through
  `KNIT_WRITE_VECTORS=1`, and knit-ios's emitted vectors follow; no existing vector moves until Phase 2.

## What it costs

- **Bytes:** a `pqkeys` frame of ~9 kB per sender per weekly rotation; ~1.6 kB more on each frame of a pair's first
  exchange until it confirms; nothing on a confirmed session's frames; ~2.3 kB per PQ link handshake and per Phase 3
  rekey; nothing on LoRa.
- **Custody:** one `pqkeys` row per sender, against the 200-per-sender quota.
- **The riskiest code:** re-rooting existing sessions runs through the replacement path, where ADR 2026-09.pz9g,
  ADR 2026-11.sfms and #174 all found pairs stranded. It owes mesh-lab scenarios before any device trial.
- **Dependencies:** a PQ library on Android, and an iOS deployment-target bump by Phase 2.

## What it does not cover

- **A forger holding a CRQC before Phase 2 ships**, as with PQXDH and PQ3; and after it, plaintext room posts and
  sender attribution inside a group, which only the flood signature authenticates.
- **Traffic recorded before Phase 1 ships,** and every session's traffic until it re-roots.
- **The spool pair scope's bootstrap metadata, Meshtastic and MeshCore firmware crypto, and APK signing,** which
  ADR 2026-11.spw6 covers and whose PQ step is apksigner's ML-DSA hybrid signer. spw6 also plans an SLH-DSA release
  signature on peer updates, in an ADR of its own.
- **DTLS-SRTP** until libwebrtc or the fallback above.

## Still to decide

1. A new `pqkeys` frame type, or nullable fields on `ProfileContent` (a ~2.1 kB profile without 1e; ~9 kB with it,
   over the 8,192-B cap, so the separate frame since 2026-12-04).
2. What triggers the re-root of an existing session, and whether it carries `FLAG_RESET` or a flag of its own.
3. ML-DSA-87 on both platforms (recommended since 2026-12-04), or SLH-DSA-SHA2-128s. SLH-DSA's 32-B public key fits a
   contact card whole instead of as a hash, and its security rests on hashes alone, which suits a pin that never
   changes. Against it: a ~7.9 kB signature on each weekly frame, slow signing, and no CryptoKit or Keystore support,
   so a bundled implementation and no hardware-held key on either platform.
4. Conscrypt or BouncyCastle on Android.
5. Whether a Coded PHY link skips the PQ key share.
6. The Phase 3 cadence, and whether a generation's KEM is ML-KEM-768 (PQ3's rekey choice, ~2.3 kB) or 1024 (~3.1 kB).
7. Whether the break re-mints the node id (this ADR recommends not).
8. Whether to widen the 96-bit group id if group ids re-mint for any other reason.
9. What Phase 2 does if a classical attack on Ed25519 or X25519 is confirmed before the break.

## Kept true by

Nothing yet: these are the guards the implementation owes, named so the review can hold it to them.

- `RatchetCryptoTest` vectors for the v4 root and AAD, and `keyed-v1.json` entries that knit-ios verifies.
- An `InboundPipelineTest` case: a v4 envelope on a v3 build is `UNKNOWN_ENVELOPE_VERSION` and still carried.
- A `RatchetEngineTest` case: a classical init never replaces a PQ root from a peer carrying the bit.
- A `SessionLabTest` scenario: two peers with classical sessions gain the bit while apart, re-root, and
  `assertConverged`.
- `LoraDirectSeal` tests for the window in which both pair keys are live.
- A pin test: a newer profile or `pqkeys` frame that drops the PQ key or bit is refused.

## Sources

- NIST IR 8547 (final, 2026-10-27): <https://nvlpubs.nist.gov/nistpubs/ir/2026/NIST.IR.8547.pdf>
- Signal PQXDH: <https://signal.org/docs/specifications/pqxdh/>; SPQR and the ML-KEM braid:
  <https://signal.org/blog/spqr/>, <https://signal.org/docs/specifications/mlkembraid/>
- Apple iMessage PQ3: <https://security.apple.com/blog/imessage-pq3/>
- MLS PQ ciphersuites: <https://datatracker.ietf.org/doc/draft-ietf-mls-pq-ciphersuites/>
- X-Wing: <https://datatracker.ietf.org/doc/draft-connolly-cfrg-xwing-kem/>
- RFC 9958 (post-quantum cryptography for engineers): <https://www.rfc-editor.org/rfc/rfc9958.html>
- NIST's third signature round: <https://www.nist.gov/news-events/news/2026/05/nine-candidates-advance-third-round-additional-digital-signatures-pqc>
- Tink Java releases: <https://github.com/tink-crypto/tink-java/releases>; supported key types:
  <https://developers.google.com/tink/supported-key-types>
- Android's PQC: <https://blog.google/security/security-for-the-quantum-era-implementing-post-quantum-cryptography-in-android/>
- Conscrypt releases: <https://github.com/google/conscrypt/releases>
- NSA PP-26-4956, "Immediate Actions to Push Toward Post-Quantum" (December 2026):
  <https://media.defense.gov/2026/Dec/01/2004039413/-1/-1/0/CSA_Immediate_Actions_Push_Toward_PQC.PDF>
- The joint ONCD, NSA and CISA statement, as reported: <https://thehackernews.com/2026/12/nsa-urges-immediate-post-quantum.html>
- Reviews of the lattice papers (the Cryptography Incident Review Group, Cloudflare's estimate), as summarised:
  <https://labs.cloudsecurityalliance.org/research/csa-research-note-nsa-immediate-pqc-directive-private-disclo/>

## Amendment 2026-12-04 — ML-KEM-1024, ML-DSA-87 and NSA's advisory

NSA's PP-26-4956 lists X25519 and Ed25519 among the algorithms to replace and names ML-KEM-1024 and ML-DSA-87 as its
post-quantum sets, and reviews of Anthropic's lattice papers advise the higher levels. So 1a's prekey moves to
ML-KEM-1024 and 1e's identity key to ML-DSA-87, with SLH-DSA as the alternative for the identity (open question 3).
Frames before a session confirms grow by ~1.6 kB instead of ~1.1 kB, and the `pqkeys` frame grows to ~9 kB, which
settles open question 1 for the separate frame. The forger section gains the classical case: if Ed25519 is weaker
today than believed, the immutable first pin favours whoever publishes first, so 1e ships with 1a, and a confirmed
classical attack brings Phase 2 forward (open question 9). Swapping X25519 for P-384 is ruled out. The phases, their
order and the backup-key advice are unchanged.
