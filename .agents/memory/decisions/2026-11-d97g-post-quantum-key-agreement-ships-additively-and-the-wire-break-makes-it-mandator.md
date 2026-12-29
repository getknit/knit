---
id: "2026-11.d97g"
slug: post-quantum-key-agreement-ships-additively-and-the-wire-break-makes-it-mandator
title: "post-quantum key agreement ships additively and the wire break makes it mandatory"
date: 2026-11-30
topics: [crypto, wire, security, pfs, identity, interop]
---

# ADR 2026-11.d97g — post-quantum key agreement ships additively and the wire break makes it mandatory

Status: Accepted for Phase 1a and 1e (2026-12-04, by the maintainer, as the pqxdh contract amends them; the last
amendment records them as built). Phases 1b, 1c, 1d, 2 and 3 stay Proposed. Proposed 2026-11-30, when it recorded
research and a design only; amended 2026-12-04 twice: ML-KEM-1024 and ML-DSA-87 after NSA's PP-26-4956, then Phase 1a
and 1e as built; amended 2026-12-05 for the OpenAI and Anthropic statement (context and open question 10 only, no
design change); amended 2026-12-06: 1a and 1e ship on in debug builds first, and a later order turns them on in
releases. Discussion: getknit/knit#68, with its knit-ios twin knit-ios #70; the companion decision is knit-ios
ADR 2026-12.w2fp. It amends ADR 059's 2026-08-29 amendment ("Rejected on the mesh's terms: post-quantum KEM material")
and the matching "Rejected outright for the mesh" line in `.agents/memory/roadmap.md`, both amended with it. Phases 1
and 3 below are additive under `docs/WIRE_COMPAT.md`; Phase 2 is parked as item 17 of `docs/NEXT_WIRE_BREAK.md`. The
implementation is the crypto plane's (`crypto-owner`, reviewed by `crypto-reviewer` and `security-reviewer`), and every
wire change is a paired change with knit-ios.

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
10. Whether a v4 init toward a locked peer must carry an ML-DSA-87 signature by the initiator's pinned key (added
    2026-12-05; the 2026-12-05 amendment).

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
- The joint ONCD, NSA and CISA statement (2026-12-02):
  <https://www.cisa.gov/news-events/news/joint-statement-recent-advances-cryptographic-and-cybersecurity-capabilities>
- OpenAI and Anthropic, "Joint statement on recent advances in cryptography" (2026-12-05):
  <https://openai.com/index/joint-statement-recent-advances-cryptography/>
- Anthropic's lattice papers and their Lean formalisation: <https://github.com/anthropics/formal-math/tree/main/lattices>

## Amendment 2026-12-04 — ML-KEM-1024, ML-DSA-87 and NSA's advisory

NSA's PP-26-4956 lists X25519 and Ed25519 among the algorithms to replace and names ML-KEM-1024 and ML-DSA-87 as its
post-quantum sets, and reviews of Anthropic's lattice papers advise the higher levels. So 1a's prekey moves to
ML-KEM-1024 and 1e's identity key to ML-DSA-87, with SLH-DSA as the alternative for the identity (open question 3).
Frames before a session confirms grow by ~1.6 kB instead of ~1.1 kB, and the `pqkeys` frame grows to ~9 kB, which
settles open question 1 for the separate frame. The forger section gains the classical case: if Ed25519 is weaker
today than believed, the immutable first pin favours whoever publishes first, so 1e ships with 1a, and a confirmed
classical attack brings Phase 2 forward (open question 9). Swapping X25519 for P-384 is ruled out. The phases, their
order and the backup-key advice are unchanged.

## Amendment 2026-12-04 — Phase 1a and 1e as built (pqxdh)

The maintainer accepted Phase 1a and 1e on 2026-12-04 as the pqxdh contract amends them:
`knit-pair/orders/pqxdh/contract.md`, revision 9 (knit-pair `32025e9`), whose `log.md` records what asked for each
revision. The contract is shared law with the companion decision, knit-ios ADR 2026-12.w2fp. Where the text above and
the contract disagree, the contract wins, and this section records the result. The public issue is getknit/knit#68, and
its twin is knit-ios #70. Built on `feat/pqxdh` (`9a0d88d2f`, `bd19c6471` and the engine after them) behind
`BuildConfig.POST_QUANTUM`, on by default since the interop run passed and both branches flipped it (2026-12-05), in debug
builds only since the 2026-12-06 amendment. It replaces the stage
3 draft that stood here and folds it in. Open questions 1 to 4 are settled below (a separate frame, not custodial; a
`FLAG_RESET` init with its own ctl, on readiness; ML-DSA-87; BouncyCastle). Questions 5 to 9 stay open, as do 1b, 1c,
1d, safety number v2 and the contact card's `pq` field.

### The frame, the bit and the fetch

- **`pqkeys` is not custodial.** The proposal had it "flooded and custodied one per sender, a newer one replacing the
  older". `FrameType.isCustodial` is a fixed list on every fielded build, so a new custodial type is a flag day: a build
  that knows the type holds rows that a build without it never will, the digest divergence ADR 006 forbids (the KDoc
  on `isCustodial`, the `meshpost` lesson). Custody also has no rule for a newer frame replacing an older one. The frame
  takes the route `commons` took (`docs/WIRE_COMPAT.md`): a new `type` string every shipped build relays while it has
  TTL and keeps nowhere. It floods on the first mint and on each KEM rotation, never on a timer, and a peer that missed
  it fetches it. `custody-v1.json` does not move, and the custody row of "What it costs" no longer applies.
- **Its shape.** `PqKeysContent { version, kem: PqPrekey { id, pub, sig }, idk: PqIdentity { pub, sig } }`, under a
  canonical `FrameId` (every build since v2.10.0 drops another shape) and an ordinary Ed25519 frame signature, which is
  the classical endorsement. `kem.sig` is Ed25519 over `"knit/dm/v4/pqspk" ‖ u32be(id) ‖ pub`; `idk.sig` is ML-DSA-87
  over 1,687 bytes, `"knit/pq/v1/pqkeys" ‖ nodeId ‖ sigPub ‖ hpkePub ‖ u64be(version) ‖ u32be(kem.id) ‖ kem.pub`. About
  9 kB signed; the door refuses a `signed` over `PqKeysContent.MAX_SIGNED_BYTES` (10,240) before decode.
- **The bit is `CAP_PQ = 0x1000000`** (bit 24), on the profile only, through `capabilitiesWith`: never in
  `LOCAL_CAPABILITIES`, a HELLO, an advert or a Wi-Fi Aware SSI, and only beside the ratchet bits. It is set exactly
  when post-quantum is on and a `pqkeys` frame is published. It is the hint to fetch, never the gate: a sender seals v4
  when it is ready (below), so a stale bit strands nothing. Once a pinned profile carried it, no later profile clears
  it.
- **`pqv`.** `ProfileContent.pqv` (about 13 B) rides exactly when the bit does and names the newest `pqkeys` version. A
  phone wants P's frame when its post-quantum is on, P is in its keep set, P's pinned profile carries the bit, and it
  holds no frame for P, one older than `pqv`, or one too old to be ready. A `pqv` more than 5 minutes ahead wants
  nothing until the clock passes it.
- **The ask** is `KeyReqContent.pq: [PqWant { n, v }]`, at most 32, beside the profile ask's `nodeIds` (written empty
  when there is none). It goes to P when P is linked, else to one neighbour whose pinned profile carries the bit,
  widening after a grace; a linked P that leaves two asks unanswered gets the `CAP_PQ` neighbours beside it (revision
  6), since a stranger can drain P's answer budget. **An ask is never forwarded:** a holder whose frame is older than
  `v` records nothing and asks nobody. **The author answers for its own id,** the one certain holder, where the profile
  ask skips self. The answer is the stored frame byte for byte in a `relay = false` wrapper, as a profile answer is.
- **The keep set is acceptance alone** (revision 4): `AcceptanceSnapshot.acceptsPeer`, a DM the user accepted or started
  or a co-member of a group the user accepted, never a blocked peer. Never a bare session, and never `mayAnswer`, which
  also admits any peer whose session ever sealed: requests are capped and can be dismissed, so a fork opening sessions
  from many identities would otherwise land in the want table and the at-once re-roots. It gates the wants, the frames
  kept and the at-once re-root. A stranger's frame is pinned from the flood alone, with one exception (revision 8):
  refusing a classical init from a locked peer this phone isn't ready toward raises one want for it, stranger or not,
  because the stranger pool can evict its frame while its pin stays.
- **The start-up flood waits for a link** (revision 9). The frame is recorded with a flood-owed flag before anything
  else, floods at once if a neighbour is linked, and otherwise once at the session's first link-up as the same frame and
  id. The flag survives a restart. A publish made with nobody linked would otherwise reach nobody until a peer asked.

### Keys

- **The ML-DSA-87 identity key is derived, never stored:** `ξ = HKDF(ikm = the 32-byte Ed25519 seed, salt = 0*32, info =
  "knit/pq/v1/mldsa87", L = 32)`. The seed is RFC 8032's secret key (Tink's Ed25519 private key bytes, pinned by
  `kats.mldsa87`), never the clamped scalar. Every copy of the identity (a backup, a restore, the iPhone's Keychain)
  regenerates the same key, so the pin can never be lost on its own; this replaces w2fp's stored seed. Signing is pure
  ML-DSA with an empty context, hedged on Android behind the `PqSigner` seam; a signature is verified, never compared.
- **The KEM prekey** is ML-KEM-1024, held as its 64-byte seed `d‖z` in `identity.key` (`Stored.pqPrekeys`, nullable,
  carried by backups), with an id space of its own (`kpkid`, from 1). It rotates with the X25519 prekey in the same
  write (`SPK_ROTATE_MS`, 7 days), and the newest `SPK_KEEP` (5) privates are kept. Its cadence can drift from the
  X25519 one's in edge cases (a restore, post-quantum turned on mid-week), which costs nothing: each is judged on its
  own age.
- **Readiness.** A phone is ready toward P when its post-quantum is on and it holds P's verified KEM prekey from a frame
  whose `version` is no older than `PQ_PREKEY_MAX_AGE` (28 days: four rotations against five kept). The prekey and the
  ML-DSA pin come from one frame.

### The nine checks

A receiver whose post-quantum is on reads a `pqkeys` frame in revision 1's order, the cheap checks first, so a replay
never reaches an ML-DSA verify:

1. The sender is pinned and isn't this phone. An unpinned sender's frame asks no key and is never parked; our own is
   skipped and never pinned.
2. The frame's Ed25519 signature, as for any frame.
3. Exact lengths (1,568, 64, 2,592 and 4,627 bytes) and a `kem.id` of 1 or more.
4. Order (revisions 1 and 8). A `version` more than 5 minutes ahead is refused, never clamped, so a far-future frame
   can't roll a prekey back later. One older than 28 days is refused and never pinned or stored, or a peer whose clock
   runs that slow would be locked and never ready. Otherwise the raw `version` must beat what is held, with one
   exception (revision 10): with no frame held (the pool evicted it while the pin stayed), a frame at exactly the
   pin's `versionFloor` is that frame served again, and it re-pins (`PeerPqRepository.staleFor`). Revision 8's want
   for a locked stranger needs it to land.
5. `kem.sig` under the pinned Ed25519 key.
6. FIPS 203 §7.2's modulus check, run explicitly (revision 2, `PqCrypto.acceptsEncapsulationKey`): every ByteDecode12
   coefficient is below q = 3329, whatever a library's import says. CryptoKit on macOS 27.2.1 accepted an out-of-range
   key; BouncyCastle refuses one, and the check runs all the same.
7. The pin: an ML-DSA key other than the one pinned is refused, counting `pqPinRefused`.
8. `idk.sig` over the bytes above, rebuilt from the **pinned** bundle and node id.
9. The ML-DSA key (first time only, counting `pqKeysPinned`), the KEM prekey, the watermark and the frame's bytes are
   pinned in one write that re-reads the pin.

Admission needs only step 2: no relay runs an ML-DSA verify on a frame it only carries (w2fp's ask 5). No `pqkeys`
refusal is reset evidence.

### The v4 envelope and the root

- **v4 is the form of a DM frame that carries a post-quantum init, and of no other frame.** An initiator's frames are v4
  from the init until the session confirms (messages, ticks, ctl and seed DMs and resets alike), then v2 and v3 exactly
  as today under the post-quantum root. A tick before confirmation is a signed v4. The seal picks the version from the
  row under its lock (`RatchetEngine.sealsV4`), never from the caller, which hands its classical layout and the named
  one. The plaintext is always the named `MessageContent`, never the compact layout.
- **The wire form.** `EncEnvelope { v: 4, nonce: h'', ct, keys: [], r }`, whose `RatchetInit` carries the nullable `pq:
  PqInit { kpkid, kct }`, declared last. `nonce` and `keys` ride empty, never left out, so every shipped build decodes
  and carries the envelope and drops it locally (`UNKNOWN_ENVELOPE_VERSION`, WIRE_COMPAT rule 5). Bad headers, refused
  before any key work: a v4 without `r`, its init or `pq`; a `kct` other than 1,568 bytes; a `kpkid` below 1 (revision
  7); a v2 or v3 init carrying `pq`.
- **The root** is `HKDF(ikm = 0xFF*32 ‖ DH1 ‖ DH2 ‖ DH3 ‖ ss_kem, salt = 0*32, info = "knit/dm/v4/pqxdh", L = 32)`, a
  160-byte ikm, with `ss_kem = ML-KEM-1024.Decaps(the private key for kpkid, kct)`. Everything derived from the root
  keeps its formula and label. Neither the KEM key nor `kct` enters the KDF: FIPS 203's `K = G(m ‖ H(ek))` binds the
  key, and `kct` sits under the frame signature and the AAD of every frame that carries it.
- **The binding** is 140 bytes, `"knit/dm/v4/hdr" ‖ u32be(se) ‖ ek ‖ u32be(pe) ‖ u32be(n) ‖ u8(flags) ‖ 0x01 ‖ eph ‖
  u32be(pkid) ‖ u64be(at) ‖ u32be(kpkid) ‖ SHA-256(kct)`, so a relabel or a swapped ciphertext fails the AEAD. The nonce
  is `HKDF(msgKey, 0*32, "knit/dm/v4/nonce" ‖ boundAad, 12)`.
- **Failures.** An unknown or forgotten `kpkid` takes the missing-prekey path, as an unknown `pkid` does. A corrupt
  `kct` decapsulates to a wrong secret (implicit rejection) and fails the AEAD, which feeds the reset heuristic as any
  `AEAD_FAIL` does. The engine decapsulates once per open and zeroes the secret after.
- **Resets and markers** under a post-quantum init are v4, with `FLAG_RESET` sealed into the binding, and a reset toward
  a ready peer is a v4 init. A pending classical init of our own toward a ready peer, or one whose KEM prekey moved, is
  re-rooted, never marked.

### The lock

P is **locked** once its ML-DSA key is pinned. From then on, on this phone:

- No profile clears P's ratchet bits or its X25519 prekey pin, which reverses FSR §2.1 for P; `CAP_PQ` stays sticky for
  anyone.
- No new classical init and no v1 DM go to P. A DM is sealed under a post-quantum root, or on a classical root already
  held until its re-root goes out, or it waits, as a DM to a peer with no pinned key waits today. The send side reads
  the pin table, never the profile row's bits.
- A classical init from P (a v2 or v3 frame carrying one, or a v1 DM addressed to us) never establishes, replaces or
  races a session, and counts `pqDowngradeRefused`. The refusal sits past the engine's idempotence anchor, its
  anchored-init and held-root paths and its staleness checks, so frames of a classical session already answered still
  open. A group v1 frame is still accepted: a group with a pre-ratchet member stays classical.
- **A counted refusal sends the v4 reset at once, at a threshold of 1, not 3** (the maintainer's decision), within
  today's floors: this phone's 6 h undecryptable floor and qerd's declines, and the receiver's 60 s replacement floor.
  It counts only when the frame is signed, passes `isLiveEvidence` and falls in the session's current era (ADR
  2026-09.pz9g, ADR 2026-10.gcrd), and a v1 DM only when its `sentAt` is at or after the pin time minus
  `MAX_FUTURE_SKEW_MS`. The reset is v4, so an honest peer re-seals its DMs from before its upgrade under the new root.
  Toward a peer this phone isn't ready toward, the refusal raises one want instead. No reset goes while an unconfirmed
  post-quantum init this phone sent is pending toward the peer, which adopts it by kind; one the peer confirmed is
  judged by the live-evidence gate like any other root (revision 30), or a peer that confirmed it and lost its state,
  sending only a flagged classical reset, would never be answered. The accepted cost: on a confirmed root this phone
  initiated, a crossing classical reset stamped inside the skew, or any old signed classical frame of the peer's that
  custody re-serves past the 48 h stranded tail (after a restart forgot it), buys one v4 reset of a healthy pair. That is
  at most one per peer per 6 h (the reset floor), never a dark direction.
- **The kind rule.** A post-quantum init beats a classical one whatever the ids; between two of a kind the smaller node
  id's wins, as FSR §7's both-initiate race always had it. Adopting a v4 init over our own classical init re-seals our
  unacked DMs sealed under the abandoned root (#83's loss), which the locked peer refused. It runs after ADR
  2026-10.j67x's `derivesPrevRoot` check and drops rule C's claim on the abandoned init (ADR 2026-10.4mjm), so it is
  never reclaimed. The remnant read covers a v4 loser by decapsulating its `kct`, so a message the larger id sealed on
  its own re-root survives a crossing.

### The re-root

- **The trigger:** this phone is ready toward P and holds a session whose root is classical. It fires once per root and
  cannot loop.
- **The frame** is a v4 init with `flags = FLAG_RESET`, so the 60 s floor, ADR 2026-11.sfms's held reset and the remnant
  exemption apply as to a reset, and content `ctl = CTL_PQ_ROOT` (14) with no other field (`ResetCause.PQ_ROOT`). The
  receiver replaces the session through the ordinary path and the old root drains. Nothing else happens: no 24 h
  re-seal, no forced seed flush, no row, no notification. **No echo:** the answer every opened init already gets
  (`IntroSync.onPeerFrameOpened`, held until the user accepts the sender) confirms the initiator, which then stops
  sending the 1.6 kB init.
- **When.** Both sides re-root at the next DM the user sends toward P, and seal that DM on the new session. The smaller
  node id (ASCII order) also re-roots at once when the trigger first holds, but only toward its keep set, so a
  stranger's session goes post-quantum when the user accepts or messages the stranger. **At-once re-roots are paced** by
  `PqReRootPacer`: 4 in flight and 30 an hour, a slot freed at confirmation, at another root move or after 15 minutes
  (revision 7), counted in memory, so an update or a Sybil swarm can't burn this phone's custody quota of 200 per
  sender.
- **The bookkeeping.** A re-root stamps `lastResetSentAt`, as `reRoot` always did, so the peer's floor starts and every
  reader of the stamp reads it as before. It does not start this phone's own 6 h undecryptable floor, which now reads
  `lastUnreadableResetAt`: a separate persisted stamp that every other reset cause writes beside `lastResetSentAt`.
  Schema v42 backfills `lastUnreadableResetAt = lastResetSentAt` (revision 3), since every earlier reset was a real one.
- **What a reset keeps (the stage 3 lab, draft).** The re-root numbers its epochs past every local epoch held for the
  peer and keeps its receive state, so the old root drains on both sides. A reset of any cause toward a peer whose
  stored profile carries `CAP_PQ`, or whose key is pinned, does the same: such a peer may be locked, refuse the reset
  as a downgrade and keep sealing on the replaced root against the epochs minted there, which a reset restarting at 1
  re-minted (`AEAD_FAIL se=2 pe=1`). Toward a classical peer a reset keeps ADR 027's restart at 1 and purge, so no vector
  moves. The local-epoch sweep retires nothing by its acked-past rule while a `prevRoot` drains: the acks are on the new
  root, and every epoch of the new root is younger than the drain. Abandoning our own classical init (the kind rule, our
  own re-root over it, a lost crossing) re-sends the ✓✓ sealed under it — selected by that init's root tag and the
  ledger's TTL, never by stamp — through the ordinary held-tick flush, and never toward a quiet, unaccepted peer (ADR 2026-12.ajfq keeps a DM ✓✓
  sealed, so they are dropped); a tick whose root moved between its seal and its record is held again. Each signed refused frame id counts once in `pqDowngradeRefused` and
  `pqDowngradeResetDeclined`; an unsigned v1 copy counts only `UNSIGNED_REFUSED`. A refusal whose reset was deferred (not
  ready, the 6 h floor, a qerd decline) stays owed and is retried through the same gates — at the pin whichever id is
  smaller, on the re-root tick once due, or on a later copy — until a reset seals or a final verdict settles it. Each
  retry checks the lock again (a peer blocked or no longer kept since is owed nothing), a decline backs off from a
  minute to the 6 h floor, and an owed reset expires a day after the refusal of the newest frame it carries by signed time, the
  peer's re-seal window; a sealed reset settles every frame of the sender's. A restore's reset held for readiness goes at
  the pin to a kept peer or a group co-member (blocked or not, ADR 010); any other keeps its hold until an accept or an
  unblock releases it. A locked peer's unflagged classical follow-ups are read read-only at every refusal site (F4) and,
  over a confirmed post-quantum session they postdate (the race remnant's too), make this phone's own v4 reset owed
  through the uncounted owed-downgrade path, once per ephemeral and once per peer per 6 h (revision 28; revision 22's
  ask under the post-quantum root couldn't start the reset it asked for), judged on the raw stamp and owed with it
  clamped past the held session as a size guard, its day refreshed by every remnant that passes the gate (revision 31).
  The owed entry settles by that clock rule alone, with no root tag (revision 33, withdrawing revision 32's: a tag
  settled the debt when the root moved to the peer's own older v4 reset, delivered late after its wipe), at the accepted
  cost of at most one redundant v4 reset (another reset of ours while the peer's clock runs ahead, or the peer's own v4
  reset within the skew of the stored stamp; ADR 026's cost). A re-raise keeps its declines, its first run isn't deferred, and the back-off resumes after it (revision 32). Only an
  abandoned classical init of ours re-sends the ticks that rode it (F2). The vector
  `resetTowardPqPeerKeepsEras` pins the reset toward a `CAP_PQ` peer.
- **Group seeds** minted before the re-root stay as exposed as they were. The next mint (at most 24 h or 200 messages
  later) travels under the new root.

### Restore, the spool and the other planes

- **Restore.** A restore's reset toward a peer whose pinned profile carries `CAP_PQ` waits until this phone is ready
  toward it, so it is never classical toward a peer that locked us. The hold is in memory, and durable for a contact,
  whose armed anchor (ADR 2026-11.dgj2) brings it back through `resetOnRestoredPeersPrekey` after a restart. A
  non-contact co-member loses the hold to a restart, and the heuristic's v4 reset re-roots it, as it did every wiped
  peer before dgj2. A `pqkeys` pin also fires dgj2's `restoreResetOwed`, whose KEM half follows `PEER_PREKEYS_KEPT`. The
  restored phone mints a fresh KEM prekey and publishes a frame whose version outranks the snapshot's
  (`docs/BACKUP_FORMAT.md`); its pins and the peers' frames are carried tables.
- **The spool** (revisions 1, 3 and 5; `docs/SPOOL_PROTOCOL.md` C-4.4-15 to C-4.4-18). A DM or pair scope admits a
  member's `pqkeys` on its sender alone; a group scope and a commons take none, and knit-spool doesn't change. A phone
  keeps its own live in each such scope whose other member's pinned profile carries the bit, as **one persisted
  wrapper** shared by every scope (`IdentityKeyStore.pqSpoolWrapper`): the published payload byte for byte under a new
  id, `sentAt = now` and a fresh frame signature, so a wrap is not a publish. A round re-wraps it before anything pushes
  once its `sentAt` is at or before `now − ttlMs/2` (24 h for the 48 h DM scope), and stores it before pushing. The
  published frame can't be the copy: past 48 h, C-9.2-1's outward guard and the spool's tombstones (S-6.2-4) refuse it.
  A pulled `pqkeys` is delivered to its member alone and never flooded on; key answers and the flood serve the published
  frame.
- **Other planes.** LoRa refuses `pqkeys` and v4 (`LoraFramePolicy` is an allow-list), and both are too large for a fast
  path. The doorbell keeps `pqkeys` in its `UPKEEP` set, so the flood never rings a suspended iPhone.
- **Counters,** one name each on both ports: `pqRoots` (sessions established or replaced under a v4 init: the initiator
  at mint, the responder at establish or replace, never a reclaim or a re-opened resolved init), `pqKeysPinned`,
  `pqPinRefused` and `pqDowngradeRefused`.

### The library, the vectors and the schema

- **BouncyCastle 1.86's lightweight API** (`bcprov-jdk18on`), called directly and never installed as a JCE provider, so
  it never meets the platform's own "BC". This settles open question 4. Conscrypt was ruled out: it registers no raw KEM
  service, and Tink has no standalone ML-KEM key type. BouncyCastle is pure Java, so F-Droid's byte-reproducible build
  gains no native code. Before any other code, `BouncyCastlePqTest` proved that it imports an ML-KEM-1024 key from `d‖z`
  and an ML-DSA-87 key from ξ, decapsulates and verifies, against NIST ACVP answers (7 of 7). 1.87 (2026-11-11) was not
  taken.
- **Seams.** Encapsulation (`KemEncapsulator`) and signing (`PqSigner`) sit behind seams. Production encapsulates with a
  fresh `m` and signs hedged; the recorded and deterministic forms live in the test sources only (`PqTestSeams.kt`). iOS
  can seed neither, so a transcript is rebuilt from a recorded `kct`, and a signature is verified.
- **Vectors,** per the contract. The v4 KATs (`kats.mlkem1024`, `kats.mldsa87`, `kats.pqxdh`), the `dmV4` transcript
  with a re-root, and seven negatives go in `vectors/ratchet-v1.json` (`RatchetVectorTest`). The `pqkeys` frame, the
  profile with the bit and `pqv`, and the rejects (two of them clock rejects against a fixed `now`) go in
  `vectors/keyed-v1.json` (`KeyedVectorTest`). iOS's frames come back in `vectors/ios-emitted-v1.json`. Entries are
  added and none moves.
- **Schema v42** (`MIGRATION_41_42`): the tables `peer_pq_pins` and `peer_pq_keys`, `peers.pqv`, and on
  `ratchet_sessions` the columns `rootIsPq`, `prevRootIsPq`, `initKpkid`, `initKct` (the init is rebuilt from the row on
  every seal) and `lastUnreadableResetAt`. v2.14.0-alpha.1 shipped v41. The sticker-pack branch planned a v42 too, and
  whichever merges second renumbers.

### Android-local decisions

- **Two side tables,** never columns on `peers`, whose `SELECT *` every directory emission reads and whose upsert is a
  full replace. `peer_pq_pins` holds the hash of the ML-DSA key, the pin time and a `versionFloor` that only climbs and
  outlives the frame, so an eviction never lets an older authentic frame roll the prekey back. Neither table is swept
  with `peers`: `sweepCap` evicting a stranger's row must not reopen first pin to a forger. The pins have their own cap
  (`PeerPqRepository.MAX_PINS`, 5,000), which evicts pins with no `peers` row first and never a kept one. Frames outside
  the keep set share a pool capped at `POOL_MAX_BYTES` (1 MB), strangers first.
- **A per-sender hourly floor** (`PqSenderFloor`). Outside the keep set a sender gets one verify attempt an hour,
  accepted or refused, so a stranger can't buy an ML-DSA verify and a 9 kB write with every frame.
- **`PqDropped`** remembers the ids of `pqkeys` frames dropped unread or refused for a reason a later answer may not
  share (sender unpinned, post-quantum off, outside the clock window, evicted). An answer reuses its flood's id, which
  the router would dedup, so `InboundPipeline.reopenPqKeysFor` reopens them for a wanted sender. It notes only frames of
  `pqkeys` size, a sender's first four ids within the `SeenSet` window, and 256 senders, never evicting a live entry.
- **Answer budgets** (`PqAnswerGate`). Per asker, 72 KiB (eight frames) refilled over 10 minutes. Overall, 288 KiB for
  askers outside the keep set; a kept asker never draws on it, so a crowd of fresh identities can't starve a contact. A
  25 s serve memo folds duplicate asks. The asks (`PqAskPlanner`): a 60 s grace, a cooldown climbing to 15 minutes, and
  256 wants apart from the profile's.
- **The switch.** `BuildConfig.POST_QUANTUM` (`-PpostQuantum`; on by default in debug builds since the flip, off in
  release-type builds by the 2026-12-06 amendment), the debug bridge's
  `RATCHET --es pq on|off|default`, and the lab's `withheldCapabilities`. It can't turn post-quantum off once this
  identity has published a `pqkeys` frame or pinned any peer's ML-DSA key: it logs one line and stays on. A release
  build has no switch.
- **The door reads v4 strictly.** A v4 that carries a `nonce` or any wrapped `keys` is a bad header too.
- **Narrowings,** each reported to the supervisor. The next-seal re-root runs only at a DM the user sends, never at a
  ctl, a tick or an answer. The walkie's unsigned talk chunk is never v4: while our post-quantum init is unconfirmed the
  walkie sends nothing, and the init's answer confirms it in seconds. An unsigned v3 tick carrying a classical init is
  still admitted, because `vectors/ratchet-v1.json`'s frozen `ctlPlane` step 17 pins it; an unsigned v4 is refused, an
  unsigned v3 carrying `pq` is a bad header, and this build sends neither.

### Corrections to the text above

- **The group id** is `Conversations.groupIdFor`, 12 bytes of SHA-256 (`GROUP_ID_BYTES`), not
  `data/message/Conversations.kt:223`.
- **The vectors are split,** not all in `keyed-v1.json`: the v4 inits and transcripts are `ratchet-v1.json`'s, and the
  `pqkeys` frames `keyed-v1.json`'s ("Platforms and libraries", "Kept true by").
- **The race rule** is FSR §7's both-initiate race (`RatchetEngine.resolveRace`, whose adoption ADR 023 amended), not
  ADR 2026-09.pz9g, which is the era rule. The kind rule now runs before it.
- **The gate and the lock.** A sender seals v4 on readiness alone, not on the bit and the prekey together; the bit is
  the hint to fetch. An existing session re-roots on readiness, not when both profiles carry the bit. The lock is the
  ML-DSA pin: a pinned bit is sticky, and it locks nothing.
- **`pqkeys`** is flooded and fetched, never custodied, and costs custody nothing.

### Accepted consequences

From the contract's §11 (revisions 1 and 8):

- **Two kinds of iPhone until Phase 2.** An iPhone on iOS 18 to 25 keeps classical sessions, never claims its
  post-quantum identity, and weakens every group it is in. Any claim about post-quantum protection names iOS 26 and the
  phone on the other end.
- **A locked peer that loses the ability is unreachable from the phones that locked it.** No shipped path does this,
  since the key is derived and an iPhone's OS doesn't go back; a debug downgrade of the app does.
- **Until a peer's `pqkeys` arrives, DMs to it are classical,** and someone who blocks the frame keeps them so. After
  the pin, they can't. A peer whose clock runs more than 28 days slow is never pinned and stays classical.
- **A phone that missed a rotation's flood** learns of it from `pqv` and asks. Until an answer lands it initiates on the
  older prekey, which the peer keeps for five rotations. Past 28 days a held prekey isn't ready, and a DM to a locked
  peer waits for the answer.
- **A stranger's session stays classical** until the user accepts the stranger or messages them.
- **The LoRa compact DM is classical** (the maintainer's decision). Toward a peer with a bound LoRa board, every DM's
  content also goes out as `LoraDirectSeal` (static-static X25519, no forward secrecy) until 1b. It keeps sending, and
  the user-facing copy names it.
- **The first frames of a session grow by about 1.6 kB** and leave the fast paths until it confirms. An OS or app update
  re-roots every eligible session, half of them at once.
- **Not covered:** a forger with a quantum computer before Phase 2; traffic recorded before a session re-roots; group
  seeds until their next mint; groups pinned to v1; the LoRa compact DM (1b), the link seal (1c), the spool pair scope's
  bootstrap metadata and calls' DTLS-SRTP; and the backup recovery key (1d), which now also guards the ML-DSA key
  derived from the backed-up seed.

### Kept true by

- `PqCryptoTest`, `BouncyCastlePqTest` (NIST ACVP answers), `RatchetCryptoTest`'s v4 layouts (v3's frozen beside them),
  `IdentityKeyStorePqTest` (a rotation keeps the post-quantum fields), `PostQuantumSwitchTest` and `PqReadinessTest`.
- `ProtocolTest` (the bit, never in a HELLO or an SSI), `WireSerializationTest` (the new fields round-trip, and a frame
  without them is byte for byte what it was), `LoraFramePolicyTest` and `DoorbellPolicyTest`.
- `PqKeysInboundTest`, `PeerPqRepositoryTest`, `KeyExchangePqTest`, `MeshManagerTest`'s post-quantum cases, and
  `InboundPipelineTest`'s post-quantum section: each of the nine checks, the lock against a newer profile and a newer
  `pqkeys`, `anEnvelopeOfAnUnknownVersionIsDroppedLocallyAndStillCarried`, the bad headers, and
  `aPreEraRefusalOrAnUnsignedV4NeverSendsAReset`.
- `RatchetEnginePqTest` (v4 establish and confirm, an unknown `kpkid`, a tampered `kct`, the lock, the kind rule, the
  remnant read of a v4 loser), `RatchetSessionsPqTest` and `PqReRootPacerTest`.
- `SpoolPqKeysTest`, the `pqkeys` cases of `ScopeFramesTest` and `ScopeSyncTest`, `KnitDatabaseMigrationTest` (v42 and
  its backfill) and `BackupTablesTest`.
- **Owed before the first handoff:** the contract's vector entries, and the mesh-lab scenarios, each ending in
  `assertConverged`: a classical pair gains the bit apart, re-roots and converges; crossing re-roots; an old build
  carrying v4 between two new ones; a restore, then a re-root; a missed rotation fetched on `pqv`; and the
  malicious-fork cases. Device trials T1 to T3 follow the flip.

### Parity with knit-ios (contract revisions 37 to 42, 2026-12-06)

A read of both ports against the contract settled where they differed, and each rule below is now law on both:

- **The lock binds the keep set only.** A pinned stranger's profile is stored unlocked: its prekey and ratchet bits can
  clear, while `CAP_PQ` stays sticky. A reset keeps its eras toward any peer whose stored profile carries `CAP_PQ` or
  whose ML-DSA key is pinned, read from the raw pin, kept or not (F1).
- **Only a first send or a flush re-roots.** A re-seal of DMs already sent (a reset's 24 h window, its second pass,
  a kind loss) never carries a re-root.
- **A walkie chunk waits for a confirmed session.** It goes unsigned on the radio, so it never carries an init.
- **A pending init of ours is judged in order** (§7): a superseded prekey (`pkid`, or `kpkid` while ready) re-roots it;
  over our own pending classical reset still inside its 60 s floor, a reset toward a ready peer waits; a classical init
  toward a ready peer is re-rooted, never marked. The restore's re-mark and resend follow the order except the first
  rule, which waits for the restore re-root's own floor and cap (dgj2).
- **A counted refusal whose reset doesn't go stays owed** (§8), and so does a remnant: retried at the pin, on each
  periodic pass and before a held restore reset; declines back off from 60 s to 6 h; an entry expires 24 h after its
  newest refusal; a refresh raises the remnant's stamp to the newest clamped one; a full table gives up a roster-only
  debt for a direct contact's. A held restore reset declined for a reason that will clear stays held and retries the
  same way; one declined because a reset already went is done.
- **The `pqkeys` serve pool has three tiers** (§5): a direct contact's frame (accepted, verified or written to) is
  never evicted; a frame kept only through a group roster sits in its own 2 MiB tier, oldest first; every other
  peer's goes in the pool, strangers before linked peers. Rosters aren't bounded by acceptance, so the roster tier
  needs its own cap. Pins of rostered peers stay unbounded at about 100 B each; evicting one would reopen first-pin.
- **A race** re-seals our last 24 h on a win only while no peer init is anchored, and on a loss whenever the abandoned
  init was our own re-root or a pending classical reset (`lastResetSentAt > 0` and at or after `establishedAt`,
  a restore's mark included).
- **`pqDowngradeRefused` counts once per sender and frame id**, before the gates; how many copies of a refused frame
  arrive depends on the paths, not the peer. The pin-time rule applies to a v1 DM only.
- **The KEM prekey rotates on its own 7-day age**, in the X25519 rotation's write when both are due, never younger.
- **A re-root takes the floor rule first** (revision 42). When §9's own re-root judges our pending init, the 60 s floor
  over §9's pending classical reset (`lastResetSentAt > 0` and at or after `establishedAt`, whatever the slot holds, a
  restore's marked first contact included) runs before the superseded-prekey rule: the peer may have adopted the marked
  init, and a re-root is never urgent. Past the floor a superseded prekey re-roots, carrying `CTL_SESSION_RESET`.
- **The locked bits are ratchet, cryptoV3 and inlineAck** (revision 42). Every build that can pin a post-quantum key
  reads inline acks; clearing the bit only moves the delivered tick onto an extra sealed frame.
- **What a verify costs** (revision 42). Only a direct contact skips the per-sender `pqkeys` limit (Android: one an
  hour); a roster-only peer meets it, since one hostile contact can roster many identities. Senders outside the keep
  set also draw on one bucket all of them share (both ports: 32, one back per 10 s) before the ML-DSA verify and the
  store.
- **The one-off want lives with its debt** (revision 42): raised again by each not-ready retry, it ends when the owed
  reset settles or expires, at the pin, or at readiness, in place of the want table's expiry.
- **The owed retry runs forced at a DM accept or verify and at an unblock** (revision 42), whether or not a restore hold
  exists, so a roster-only debt deferred on the shared budget goes once the user accepts its sender; before a held
  restore reset it still runs first, and once. A refusal past the group-only budget goes to the 3-frame heuristic and
  is settled; only a remnant stays owed past it. A full owed table evicts the oldest debt of the lowest tier present,
  the new one included.
- **A sealed re-ask ends a held restore reset** (revision 42): the peer runs the same reset arm on the ask under the
  adopted root. A re-ask that fails to seal keeps the hold. qerd's minute after the peer adopted an init or reset of
  ours is a decline that keeps the hold where a port's restore reset goes as an unreadable reset (iOS); Android's goes
  as `AFTER_WIPE`, whose plan marks or declines before qerd's rule, so it never meets that decline.

### Follow-ups for the maintainer

- `KeyExchange` computes its `kept` exemption eagerly, from a link id the asker only claimed. It should come from a
  proven link id (`LinkClaims`, #232), computed once an answerable frame is found.
- A forger can take a sender's four `PqDropped` slots, which delays the real flood's reopening by up to 10 minutes.
- The deferred start-up flood's flag clears when the flood goes out, even when the only link it went to is hostile; the
  frame then waits for a peer's ask.
- `ContactImporter` and `AddContactViewModel` write pins outside a transaction (the #98 class), as they did before.
- `SpoolPqKeys.current` re-wraps the wrapper `identity.key` holds without checking that its payload is the published
  frame's; a defence-in-depth check is owed, and so is a floor on the TTL a round hands it.

## Amendment 2026-12-05 — the private findings are classical, and the lattice papers are not them

OpenAI and Anthropic said on 2026-12-05 that the discoveries behind the ONCD, NSA and CISA statement are theirs, found
separately while testing unreleased models. Three of its sentences correct this ADR's context:

- The weaknesses are "in the underlying mathematics and have always existed": cryptanalysis, not quantum hardware.
- "These findings do not affect NIST's post-quantum standards", whose math does "not share the same weaknesses". What
  is weakened is therefore in the classical public-key families: factoring and discrete logarithms, RSA, (EC)DH, ECDSA,
  EdDSA. No scheme or curve is named, the methods are not published, and the statement repeats "not an immediate
  threat".
- "These weaknesses are also unrelated to Anthropic's recent papers on lattice cryptography." The 2026-12-04 context
  paragraph sets the two side by side, and its lattice source is a note titled after the private disclosures; they are
  separate tracks. The papers' result is asymptotic, and their README says it is "not practical for the parameter sets
  of ML-KEM and ML-DSA".

What that changes:

- **Nothing in the choice of sets.** ML-KEM-1024 and ML-DSA-87 stand on CNSA 2.0 and the lattice reviewers' margin
  advice, as before, and the statement removes the worry that the private findings reach lattices. Question 3 stays
  settled; the only new argument for SLH-DSA, mathematical diversity, is a commentator's, not the statement's.
- **The hybrid is the right shape.** If X25519 is the weakened math, the v4 root's `ss_kem` keeps every v4 session's
  confidentiality against a recorder. The classical sessions, v1 DMs, the LoRa compact DM, `LoraDirectSeal`, the spool
  pair scope and group seeds minted before a re-root keep only X25519, as "Accepted consequences" lists.
- **ξ's derivation is load-bearing.** A discrete-log attack on Curve25519 yields the clamped scalar, not the RFC 8032
  seed behind it (SHA-512 is not inverted), so the ML-DSA key derived from the seed survives the classical break that
  the statement makes plausible. Any change that derives ξ, or any post-quantum secret, from material a public key
  determines would give that up; knit-ios's derivation must stay the same.
- **The classical forger moves from hypothesis to plausible.** The first-pin race (the forger section) favours whoever
  publishes first, so every honest pin made before such an attack is practical is one a forger can no longer take: an
  argument for fielding 1a and 1e in the next release rather than at stable. Question 9 is still open, and the
  statement does not confirm Ed25519 or X25519 specifically.
- **A v4 init's authentication is classical.** The lock refuses classical inits, but a v4 init, a reset and the re-root
  included, is authenticated by the frame's Ed25519 signature and DH1 over the X25519 identity. A forger who can
  recover both scalars from the public keys can encapsulate to the victim's pinned KEM prekey itself and seal a v4
  `FLAG_RESET` init as the peer. The victim replaces the session, and what it sends next is under a root the forger
  holds, until a reset (6 h floor) repairs it; the ML-DSA pin authenticates only the responder's prekey. This is
  PQXDH's stated limit, and the statement turns it from a quantum forger's into a possible classical one. Open
  question 10 asks whether a locked peer should accept a v4 init only with an ML-DSA-87 signature by the initiator's
  pinned key over its binding. Against it: 4,627 B on every frame that carries the init until it confirms (about
  6.2 kB with `kct`), on links, custody and spool; the LoRa plane carries no DM init. Phase 3's generations heal only if
  their KEMs go to the peer's ML-DSA-signed prekeys, and a forged reset would return them to generation 0, so the reset
  path needs the signature either way. While v4 is unfielded on both platforms, adding it costs a contract revision and
  new vectors, not a wire version.

## Amendment 2026-12-06 — 1a and 1e ship in debug builds first

The maintainer chose on 2026-12-06, as the pqxdh contract's revision 43 records, to merge `feat/pqxdh` before releases
turn post-quantum on:

- **The default is per build type.** `BuildConfig.POST_QUANTUM` is on in the `debug` build type and off in `release`,
  and so in `staging` and `nonMinifiedRelease`, which take release's fields through `initWith`. The code ships in every
  build and nothing is stripped. `-PpostQuantum=true|false` still overrides both, and a release build still has no
  run-time switch. knit-ios builds it on in its Debug configuration and off in Release, which TestFlight and the App
  Store use.
- **A release build over a committed identity stays on.** The switch's rule is unchanged: once this identity has
  published a `pqkeys` frame or pinned a peer's ML-DSA key, nothing turns it off. A phone that ran a debug build and then
  takes a release keeps post-quantum, and so does an iPhone whose Debug and TestFlight installs share the Keychain
  identity. `PostQuantumSwitchTest.aReleaseBuildDefaultingOffStaysOnOverAPublishedIdentity` and
  `PqKeysLabTest.aBuildDefaultingOffStaysOnOverAPublishedIdentity` pin it.
- **The release gate checks the default.** `scripts/release-defaults-gate.sh` reads the release build's generated
  `BuildConfig` in the CI release job and the GitHub release workflow, and fails if `POST_QUANTUM` is on. Before the
  merge, the R8 `staging` APK runs through onboarding on an emulator and shows no `CAP_PQ` in its profile and no
  `pqkeys` published.
- **The copy says built and upcoming.** The changelog, README and `SECURITY.md` say post-quantum protection is built and
  coming in a future release, with the scope above as what is coming. None says a release protects anything with it
  yet.
- **Turning it on in releases is a later order.** That order changes the release default, drops the gate's line and
  rewrites the copy as current. Trials T1 and T2 ran on debug builds, so they stand. The 2026-12-05 amendment's case for
  fielding 1a and 1e in the next release is now the case for that order.

## Amendment 2026-12-07 — a stale re-root is refused, and a new session re-roots at once (relay-reroot)

Status: Accepted with the paired change `relay-reroot` (knit-next #392; the relay-reroot contract, revisions 1 to 5).
Post-quantum sessions only, so debug builds alone today. No wire, vector or schema change. It amends the pqxdh
contract's §8 and §9, and narrows #184 for re-roots.

**What was observed.** Two post-quantum phones that meet only over a relay re-root on their first DMs. When both write at
once the two re-roots cross, and under seeded chaos about one pair in eighteen ended on two roots (#184's order): the
winner confirms its own re-root on the loser's answer, and only then pulls the loser's flagged `CTL_PQ_ROOT` init out of
the pair scope or the retiring classical scope. A confirmed session is no race, and ADR 024 exempts `FLAG_RESET` from the
remnant guard, so the stale init was adopted as a replacement.

**Rule 1: a stale re-root is never adopted.** A session that is confirmed, that this phone initiated, and whose root is
post-quantum never adopts an init whose frame's content is `ctl = 14`. The peer sends `CTL_PQ_ROOT` only from a classical
root, and it answered our post-quantum one, so the init was sealed before it learned of that root.

- `RatchetEngine.resolveSession` refuses it after the anchor, the race, the stale-`at` and the downgrade checks and before
  the replacement floor: the frame is judged under the current roots only, nothing is anchored, floored or read as a
  remnant, and the verdict is `OpenOutcome.Failed.STALE_RE_ROOT`, ranked above `DUPLICATE` as `RESET_FLOORED` is (#251).
- The ctl is known only once the frame decrypts under the candidate root, so `InboundPipeline` peeks again with
  `OpenContext.ctlPqRoot` set when the first peek opened a ctl 14 carrying an init, and commits with the same field.
  `ratchetOnly` counts its refusal as missed. The talk, beacon and link callers commit without decoding and carry none.
- `DropReason.RATCHET_STALE_RE_ROOT` feeds the reset heuristic like any undecryptable frame, once per id with its floors,
  and never reopens the id: the frame never opens later.
- Inside the replacement floor the first peek cannot open the frame (the floored init's root is no candidate), so it is
  held once as `RESET_FLOORED` (ADR 2026-11.sfms) and refused when the floor ends and it is re-opened.
- Untouched: `ctl = 1` (a reset, including a re-root over our own pending classical reset), a v4 marker, the race, and a
  session we answered. #184 stays open for resets.
- A peer that really is back on a classical root sends at most one `ctl = 14` per era, which the era gate usually counts
  as pre-era, so these refusals rarely reach our heuristic. The pair heals from the peer's own v4 reset (`ctl = 1`) or the
  downgrade path, which rule 1 leaves alone. In #184's order the refused frame is in-era and counts: one id per
  crossing, under the heuristic's three. No restored row sends `ctl = 14` toward a peer holding a newer post-quantum root:
  session tables are never restored, and every restore reset carries `ctl = 1`.

**Rule 2: a new session counts as active.** §9 revision 10's at-once test widens: the smaller id re-roots at once when a
DM was sealed or opened in the last 7 days, or when the session's current root was established in the last 7 days and is
not our own unanswered init (not `weAreInitiator && !confirmed`). Every other gate stands: the smaller id, the keep set,
readiness, a classical root, and `PqReRootPacer`. The 60 s pass orders the owed downgrade retries, then the held restore
resets, then the at-once re-roots. The gate is `PqReRootGate`.

- An `establishedAt` past `now + MAX_FUTURE_SKEW_MS` is ignored while it is in the future: a peer whose clock runs fast
  cannot keep a dormant pair new. Nothing is stored for it, so once our clock reaches the stamp the session counts as new for
  7 days, and a pair whose peer ran two weeks fast gets one paced re-root two weeks late; accepted.

- Our own unanswered init — a first contact, a reset, a restore's held reset or its after-wipe mark — never qualifies by
  its stamp: the restore hold keeps its gates, back-off and revision 34's order, and `pqRoot` counts `ctl = 14` sends only.
- On Android the DM test is `MessageDao.newestSentAt`: the newest row of any kind in the DM thread (a notice too), on the
  clock that wrote it. A card exchange writes no row, so a card-only pair is active by its establishment alone.
- Reach on Android is small: a classical first contact over cards already has its first DM's row. The unheld crossing
  rate is reported, not required to fall.

**Rule 4 lives elsewhere.** Adopting a peer's init replays what custody holds under it (contract §4) is recorded in ADR
2026-11.sfms's amendment of the same date, beside the floored re-open it generalises.

**Kept true by.** `RatchetEnginePqTest` (the refusal, its edges, the reclaim, the rank above `DUPLICATE`),
`InboundPipelineTest` (the second peek, the counter, no reopen), `PqReRootGateTest`, and `PqSessionLabTest`'s
relay-only scenarios: the card control, the radio-pinned post-quantum first root, and both forced crossings.

## Amendment 2026-12-27 — §8's lock refusals and §9's re-root are replaced for pairs in the session set

A pair is in the DM session set (ADR 2026-12.p57z; the knit-pair contract `session-set` §1) when this phone's
post-quantum is on and the peer's ML-DSA key is pinned here or a v4 init of the peer's has opened here, and the set replaces the pqxdh contract's §8 and §9 arms only such a pair reaches (contract §9): the kind rule,
F1 to F4, the owed downgrade reset, the held restore reset, the re-ask, the race and kind-loss re-seals, and the
`CTL_PQ_ROOT` re-root with its triggers, pacer and skew wait, along with relay-reroot's rules 1 and 2 (the 2026-12-07
amendment above). A lock refusal in the set is an input to the core (`SessionEvent.DowngradeRefused`): the refusing
side declares a loss (contract §6) instead of owing a downgrade reset. `CTL_PQ_ROOT` (14) is retired: never sent, and
a no-op on receipt (`docs/WIRE_COMPAT.md`). An arm a classical pair can reach stays, as it is, in FSR §7's frozen
engine (contract revision 57). Kept true by `RatchetSessionsSetTest`, `SessionSetVectorTest` and the session-set lab
cases.
