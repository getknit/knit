# Wire forward-compatibility

Read this before touching anything under `mesh/protocol/` or `mesh/crypto/`. Once the app has a real
installed base, a breaking wire change silently partitions the mesh (there is no version negotiation
that can route around it). The format is layered specifically so that almost every future change can be
**additive** instead. These rules keep it that way.

## The layered wire (why it is resilient)

`mesh/protocol/Wire.kt` defines three layers, serialized with one CBOR config
(`ignoreUnknownKeys = true`, `encodeDefaults = false`):

1. **`WireEnvelope`** — the on-radio unit, **frozen forever**. Holds the mutable routing counters
   (`ttl`/`hops`), a `relay` flag, the raw Ed25519 `sig`, and the opaque `signed` blob. It is the only
   layer a relay re-encodes: `WireEnvelope.relayed()` rewrites only `ttl`/`hops` and reuses `signed` +
   `sig` **by reference**, so the bytes the originator signed are forwarded verbatim at every hop.
2. **`RelayEnvelope`** — what `signed` decodes to: only the cleartext fields a relay or store-and-forward
   carrier needs to route (`type`, `id`, `senderId`, `sentAt`, `recipientId`, `group`) plus an opaque
   `payload`. Relays never re-encode it, so additive fields here survive an old relay too.
3. **Per-type content** (`ChatContent`, `ProfileContent`, …) inside `payload`. Only endpoints parse it.

Two load-bearing decisions you must not undo:

- **`sig`, `signed`, and `payload` are `@ByteString ByteArray` (opaque), never nested `@Serializable`
  objects.** If `signed` were a nested object, the outer re-encode on relay could legally reorder CBOR
  keys and break the signature — the exact bomb the layering removes.
- **`RelayEnvelope.type` is a plain `String` discriminator on a concrete class, not kotlinx sealed
  polymorphism.** An unknown `@SerialName` makes a polymorphic decode *throw* (→ frame dropped, not even
  relayed). A plain string decodes fine, so an old build still routes and forwards a `type` it doesn't
  understand — closing the new-frame-type black hole.

## The four version layers

Each evolves independently; bump the right one:

- **Endpoint-info `protoVersion` + `capabilities`** (`Protocol.VERSION` / `Protocol.CAP_*`): the
  advert/handshake hint (Wi-Fi Aware `serviceSpecificInfo` / the BLE service-data payload), known at
  connection time, **unauthenticated** — a routing/degradation hint only, never a trust input.
- **`RelayEnvelope.type` registry**: `chat`, `groupupdate`, `groupleave`, `profile`, `receipt`,
  `reaction`, `blobreq`, `keyreq`, `typing`, `commons` (non-custodial; the spool commons' post, spec §7.4),
  `blobhave` and `blobhas` (the blob holder query and its answer: unsigned, point-to-point, ADR 2026-10.6e5t),
  `blobprog` (a file receiver's progress report to its sender: unsigned, point-to-point, ADR 2026-10.nsr7),
  `blobcancel` (an asker withdraws its ask: unsigned, point-to-point, ADR 2026-10.nsr7),
  `talk` (one walkie chunk sealed on the DM ratchet: unsigned, non-custodial, flooded a few hops at most,
  `docs/VOICE_CALLS.md` §3.11), `link` (a direct link's offer or answer: signed, never flooded, custodied or relayed,
  ADR 2026-10.a5yj, `docs/DIRECT_LINKS.md`), `pqkeys` (a phone's post-quantum keys: signed, flooded once per
  publish, non-custodial, fetched with `keyreq`'s `pq` ask, ADR 2026-11.d97g; the precedent below),
  `gcall` and `gtalk` (the group walkie's key beacon and chunk: signed, non-custodial, relayed one hop by type and only
  once verified; in every build since 2.14.0-alpha.0, ADR 2026-11.ry36; `.agents/context/crypto.md`). The beacon's sealed `gt` payload
  gained `p` additively: absent on a here, so a here is Phase 1's bytes, and 1 on a leave, whose `k` is empty and never
  padded (a decoder without `p` must not read a key out of a leave). It gained `g` additively too (ADR 2026-11.ry36's
  amendment of 2026-11-27): absent on every group-sealed beacon, which keeps its bytes, and the group's id on the
  pairwise here, a `gcall` addressed to one member with no group in its envelope and a v2 DM seal. A build that predates
  it drops an addressed `gcall` unread (its beacon gate wants a group and no recipient). A `gcall` naming its group may
  carry a lane invite instead of a beacon (ADR 2026-12.fc65, experimental, Android only): a binary payload led by the
  version byte `0x02` (`mesh/crypto/GroupLaneSeal`, the host's `GroupLaneInvite` sealed under its talk key), never the
  CBOR map a beacon's `ChatContent` starts with. Additive: a build that predates it fails that decode and drops the frame
  before any ratchet peek, counting `GROUP_CALL_UNOPENED` once per invite; iOS, which has no Wi-Fi Direct, must drop it
  the same way and never read it as a beacon.
  (`meshpost` is **burned**: minted on an unpushed branch in September 2026 and withdrawn before it
  shipped — never reuse the string, since a lab build may still hold a frame of it.)
- **`EncEnvelope.v`**: the E2E crypto scheme — `1` = static keys (AES-GCM + per-recipient HPKE wrap),
  `2` = the ratchet schemes (AES-GCM under a derived key, `keys` empty; the DM form's header rides
  `EncEnvelope.r` — `docs/FORWARD_SECRECY_RATCHET.md` — and the group sender-key form's rides
  `EncEnvelope.g` — `docs/GROUP_FORWARD_SECRECY.md`; forms split on addressing, not on `v`),
  `3` = the DM ratchet with a derived nonce (the field rides empty), a header-bound AAD and the labeled
  `MessageContentV2` plaintext (ADR 059; `docs/FORWARD_SECRECY_RATCHET.md` §5),
  `4` = the form a DM frame takes while it carries a post-quantum init (`RatchetInit.pq`), until its session
  confirms, with the named `MessageContent` inside, never the compact one (ADR 2026-11.d97g;
  `docs/FORWARD_SECRECY_RATCHET.md` §5). A future compact group form takes the next free number.
- **`MessageContent.v`**: the decrypted plaintext schema (never emitted while it equals the default — which
  is why the v3 compact schema is discriminated by `EncEnvelope.v` and carries a label-0 version of its own).

## Rules that keep changes additive

1. **Add only nullable/defaulted fields.** New fields on any wire/content/envelope type MUST be
   `T? = null` or have a default — `encodeDefaults = false` then omits them on the wire and
   `ignoreUnknownKeys = true` makes an older peer ignore a newer peer's extra field. Precedent:
   `ProfileContent.deviceTag`, `protoVersion`, `capabilities`. (Exception: `@ByteString ByteArray` fields
   are kept non-default — kotlinx can't cheaply detect a default `ByteArray` — so add a new opaque blob
   as its own type, not a defaulted `ByteArray` field.)
2. **Never rename, re-type, or repurpose an existing field.** CBOR keys by the Kotlin property name;
   changing a name, type, or *meaning* in place silently mis-decodes against deployed peers. To change
   semantics, add a new field and deprecate the old.
3. **Never recycle a `type` string** (or a capability bit position). A retired `type` is burned forever;
   reusing it makes an old peer decode the new frame as the old type. Capability bits and version numbers
   are append-only; versions only increase.
4. **Signature input is the whole `signed` blob, verbatim.** `MeshManager.sign` signs
   `WireCodec.encodeEnvelope(env)`; `verifyInbound`/`canCarry` verify against the exact `wire.signed`
   bytes received. Do not reintroduce a per-field canonicalization or re-encode-before-verify step — the
   verbatim-bytes contract is what makes additive fields safe through old relays. `ttl`/`hops` are the
   only mutable-in-flight fields and they live in the (unsigned) `WireEnvelope`, never in `signed`; if
   you ever need another in-flight-mutable field, it MUST go in `WireEnvelope` (unsigned), not in
   `RelayEnvelope`.
5. **A version gate is a *delivery* gate, not a *relay* gate.** An unknown `EncEnvelope.v` /
   `MessageContent.v` → drop locally + `metrics.onDropped(...)`, but still relay/carry (never throw out
   of `onDeliver`; never gate `canCarry` on a scheme version) so a peer that *can* read it still
   receives it.
6. **Every nullable nested `@Serializable` type carries at least one required field.** kotlinx-cbor reads
   an empty map as `null` for a nullable nested field, while iOS reads it as an object with its defaults,
   or fails the whole payload. A nested type whose every field is defaulted can encode as `{}` and then
   means two things. A required field keeps the map non-empty. `IosPayloadShapesTest` pins the quirk.
7. **An envelope `id` has the shape its type is minted with** (`FrameId.admits`, ADR 2026-10.9qr4): a `profile`
   is `profile-<senderId>-<sentAt>`, a `talk` is 11 base64url characters, and every other type, an unknown one
   included, is a `FrameId.new` id (22 base64url characters that round-trip through 16 bytes). Every inbound door
   refuses any other id before dedup, custody or relay, because Android's database drops a leading U+FEFF from
   every id it binds and would file the frame under another's row. A new frame type mints a `FrameId`; a new
   id shape is a break.

## Vectors other ports test against

`vectors/` holds the byte-exact fixtures every Knit port is tested against (`vectors/README.md`):
`wire-v1.json` (the codec fixtures `GoldenVectorTest` builds), `keyed-v1.json` (fixed identities, signed
frames, a sealed v1 DM, the safety number, the link records and the advert) and `ios-emitted-v1.json`
(frames the iOS port signs, which Tink must verify and kotlinx must re-encode to the same bytes). An
additive change adds vectors and moves none. A vector that moves is a break by the definition below, and
the iOS port fails the same day.

## Wire-breaking vs. additive changes

**Breaking** (needs a coordinated one-time bump of **both** discovery markers — Wi-Fi Aware
`SERVICE_NAME` *and* BLE `SERVICE_UUID` — plus the DB version) if it: removes, renames, re-types, or
repurposes a field or a `type`; changes `WireCodec`'s config or the `@ByteString` opacity of
`signed`/`sig`/`payload`; changes what `signed` is signed over, the AEAD `header`, the `NodeId`
derivation, or a discovery marker; makes `RelayEnvelope.type` polymorphic; or mints an envelope `id` of a shape
rule 7 does not name (every build before it drops the frame at the door).

**Additive** (safe) if it only adds a nullable/defaulted field to a content/envelope type, a new `type`
string with its own content class, or a new capability bit — and rule 4 holds.

**A sealed chat may name a key-less attachment** (ADR 2026-10.mptm): a room picture forwarded into a DM or group
keeps its public plaintext hash, so `MessageContent.attachmentKey` is null beside a set `attachmentHash`. No byte
moved and no field changed meaning — a null key has always meant "plaintext" to every reader on both platforms
(the room's own rows), so it needs no capability bit. A file passed along also reuses the ciphertext hash and key
it arrived under, which no receiver can tell from a fresh seal.

**A direct-link signal says when its sender's network is metered** (ADR 2026-10.a5yj, `docs/DIRECT_LINKS.md`
L-2-7): `LinkSignal.m`, defaulted false and so absent from every signal sent on an unmetered network, which stays
byte-for-byte what it was (`vectors/wire-v1.json` pins the OFFER and DECLINE unchanged and adds a DECLINE with `m`).
An older build ignores the key, and reads a DECLINE that carries it as links switched off: it offers again only for
something newer, which costs nothing but a link it would not have been answered for. Links run only between builds
that advertise `Protocol.CAP_INET_LINK` (`0x20000`, the bit after `CAP_LORA_DIRECT`), which every release build with
links does since 2.11.0.

**A direct-link signal may ride the pair's own radio link** (ADR 2026-10.a5yj's 2026-11-26 amendment,
`docs/DIRECT_LINKS.md` L-2-8, GitLab #237): the same signed `link` frame, byte for byte, point to point over a sealed
Bluetooth or Wi-Fi Aware link, beside the spool sigs it rode alone. No byte of `LinkSignal` moves, so no vector does. It
goes only toward a profile carrying `Protocol.CAP_LINK_SIG_RADIO` (`0x800000`, the bit after `CAP_GROUP_WALKIE`,
profile-only, OR-ed in beside `CAP_INET_LINK` by a build that wires links): an older build's router marks a radio copy's
id seen before its spool-only door drops it, which would cost the spool copy behind it. iOS has no links, and registers
the bit's name only.

A change that genuinely needs a break does **not** get to schedule one. Park it in
`docs/NEXT_WIRE_BREAK.md` — the staging list of everything waiting on the next coordinated break, so that
if one ever happens they all ride it together and no single item has to justify the partition alone.

> **Coordination-plane message tags (transport-local, not the wire).** The Wi-Fi Aware fast path frames
> its `sendMessage` payloads with a leading tag byte; the registry is **append-only** like capability
> bits: `0x01` legacy tagged-CBOR frame (kept forever), `0x02` burned, `0x03` compact frame / `0x04`
> fragment (`mesh/link/FastFrameCodec`, emitted only toward peers advertising
> `Protocol.CAP_FAST_COMPACT = 0x20`), `0x05` transcoded frame (`mesh/link/FrameTranscoder`, ADR 060, only
> toward `Protocol.CAP_FRAME_TRANSCODE = 0x80`), `0x10` **burned**: the LoRa bridge's gateway OFFER (`LoraCtl`,
> ADR 044), retired with the bridge (ADR 2026-10.rp3s). Older builds still air it; this build counts it under
> `loraRetiredCtl` and drops it before decode, and the tag is never minted again. `0x11` is the LoRa plane's
> **compact DM** (ADR 2026-10.x9fa): `tag | pairTag 4 | salt 8 | frameId 16 | sentAt u48 6 | AES-256-GCM` around the
> v3 compact content, one Meshtastic unicast with `want_ack` to the recipient's board on the Knit secondary. It is
> LoRa-only and **not a `WireEnvelope`** — never relayed, custodied or verified as one, so ADR 059's "the only unsigned
> shape is the tick" is untouched — and the sender sends it only to a pinned profile carrying `Protocol.CAP_LORA_DIRECT
> = 0x10000` (the next append-only bit); an older build that hears one anyway drops it as `UNKNOWN_TAG`. The bit is a
> send-time input read off the **pinned** profile, never a link's copy, and is OR-ed into our own profile only while
> the LoRa plane and its DM switch are both on (the profile names the board, `loraNode`, only while the plane is on). It
> is **Android-only** for now: knit-ios neither sets it nor reads `0x11`, so no compact DM is ever addressed to an
> iPhone. The seal (`knit/lora/v1/…` derivations off the identity pair secret) is pinned by `vectors/lora-direct-v1.json`.
> <!-- doc-lint: allow LoraCtl — the retired OFFER codec, named as the tag's history --> `0x03`/`0x04` re-frame only the outer `WireEnvelope` —
> `signed`/`sig` pass through byte-exact (rule 4 holds by construction); `0x05` re-encodes `signed` itself
> but the receiver **rebuilds the byte-identical canonical CBOR before verifying**, so the bytes that are
> signed, stored and relayed still never change. Adding a tag + gating cap bit is therefore additive and
> needs **no** `SERVICE_NAME` bump; old builds count-and-drop unknown non-printable tags. The compact
> form's preset deflate dictionary `DICT_V1` is frozen (golden-hash-pinned); tuning mints `DICT_V2` under a
> fresh dictId, never edits V1. The transcoder's schema 1 is frozen the same way (golden vectors + label
> map): a richer schema is a new tag. The **BLE side channel** (`mesh/bluetooth/BleSideChannel`, ADR
> 2026-09.sjaa) carries the same `0x03`/`0x04`/`0x05` units, one per extended-advertising page under
> `BleConstants.SIDE_SERVICE_UUID` (`0xFE38`; page UUIDs count up from there, presence UUIDs from `0xFE30`).
> Its gate is not a capability bit but the BLE-local **flags byte** the presence advert grew
> (`BleAdvertPayload` 23 → 24 B, `FLAG_SIDE_CHANNEL`): additive, because the older parser ignores trailing
> bytes and the older scan filter matches service data of any length, and an older build's legacy scan
> cannot decode an extended advert at all. **A new flags-byte bit is additive** under the same reasoning:
> every shipped parser tests only the bits it knows (`Parsed.sideChannel` reads bit 0 alone) and ignores
> the rest, so a bit a reader predates reads as nothing. Bit 1 is `FLAG_DIALS_GATT_PEERS` (companion change
> A3, ADR 2026-09.kwq2; knit-ios ADR 2026-09.xzpt): "I read a UUID-only peer's GATT payload, so I dial it".
> Bit 2 is `FLAG_AWARE` (GitHub #44, ADR 2026-10.2t49's 2026-10-27 amendment): "count on my Wi-Fi Aware now",
> positive, so an advert from a build that predates it never makes a peer an Aware candidate. Additive like the
> others; main builds from 2026-10-24 to 2026-10-27 wrote it with the opposite meaning, which never shipped.
> Bit 4 is `FLAG_LINK_SEAL` (knit-next #286, ADR 2026-11.8mhs): "dial me in the sealed form", a fact about the build
> rather than the controller, set exactly when the HELLO carries `CAP_LINK_SEAL`, in the clear and blinded forms
> alike. Additive like the others; it is the one bit a dialer reads to decide what its first link record is.
> The value that payload characteristic serves (`DoorbellPolicy.PAYLOAD_UUID`) is the same 24-byte advert
> payload with the digest cue zeroed, so it grows under the same rules as the advert.

> **Pre-1.0 alpha history.** The precedents below (DB v19 / v21 / v22) document the coordinated wire/discovery
> breaks taken *during pre-release alpha*, when the app had no installed base and every schema bump wiped
> destructively. They are retained as the historical break record and cross-platform rationale. **v1 is the
> production launch baseline** — the markers were reset in lockstep (`SERVICE_NAME` `_knitmesh1._tcp`, BLE
> `SERVICE_UUID` `0xFE30`, `Protocol.VERSION` `1`, DB `v1`); from v1 on the DB migrates forward (no destructive
> fallback) and any wire change either follows the additive rules above or is a real, coordinated break with a
> genuine installed base to protect.

**Precedent — populating an existing field in a new case is additive, not a rule-2 repurpose.** DB v19
began setting the already-existing `ChatContent.attachmentHash`/`attachmentMime` on E2E DM/group frames
too (with the message's *ciphertext* hash), where they were previously null — only the plaintext
broadcast room filled them. The field's *meaning* is unchanged ("the content address to pull for this
message's image"), so an old peer harmlessly ignores it (and on delivery overwrites it with the identical
value decrypted from `MessageContent`), and the frame still verifies byte-exact. The decryption key stays
sealed inside `MessageContent`. This lets a relaying **carrier** — blind to the encrypted refs — see the
blob and custody it (store-and-forward for images). No `SERVICE_NAME` bump; the DB bump is local.
*Metadata cost:* a carrier learns a message carries an image (~size); a fresh per-send attachment key
means the ciphertext hash never correlates identical images across sends.

> **Partially reverted by ADR 035 (see the un-populating precedent below).** The *hash* half stands and
> always will — it is what makes custody of attachments possible. The *mime* half was withdrawn: custody
> addresses bytes by hash and never needed the type, so the cleartext mime bought nothing and told a
> carrier whether the message was a photo or a voice note. A sealed frame now sets `attachmentHash`
> alone.

**Precedent — a coordinated break (DB v21): the 128-bit nodeId.** The nodeId was widened from an 8-char
`[a-z0-9]` (~41-bit) hash to **128 bits** of SHA-256, RFC4648-base32-encoded to a 26-char `[a-z2-7]`
string (`NodeId.kt`, salt bumped to `knit-node-id-v2:`). Since the `NodeId` derivation is a breaking
change (§ above) — every node re-derives a different id from the *same* keypair, so signatures/pins/
custody against the old ids no longer verify — all three markers bumped in lockstep: `SERVICE_NAME`
`.v6 → .v7`, BLE `SERVICE_UUID` `0xFE30 → 0xFE31`, DB `version 20 → 21` (destructive wipe clears the
stale pins + old-format custody). The BLE advert also changed shape (the id now rides as its raw 16
bytes, and the redundant service-UUID-list AD was dropped to keep the payload inside the 31-byte legacy
budget — see `BleAdvertPayload`), which the `SERVICE_UUID` bump already partitions. `Protocol.VERSION`
went `1 → 2` for honesty (nothing gates on it). The keypair itself is untouched (it lives outside the DB),
so no identity is lost — every device just re-derives a wider id.

**Precedent — a coordinated break (DB v22): de-Tink the crypto wire layout.** The published key bundle and
the crypto byte layouts were made Tink-free for cross-platform (iOS) interop: `PublicKeyBundle` now carries
two **raw 32-byte** keys (CBOR `{sigPub, hpkePub}`, `@ByteString`) instead of serialized Tink `Keyset`
protos; `IdentityKeyStore` uses the `_RAW` (NO_PREFIX) templates so `WireEnvelope.sig` is bare 64-byte RFC
8032 (was 69 = `0x01‖keyId[4]‖sig`) and `WrappedKey.wk` is bare RFC 9180 `enc‖ct` (was Tink-prefixed); and
both CBOR codecs (`WireCodec.cbor`, `cryptoCbor`) pin `useDefiniteLengthEncoding = true` (kotlinx's default
is indefinite-length, the awkward case for a Swift codec) + explicit `encodeDefaults = false`. Android keeps
Tink internally — the raw bytes are extracted from / re-imported into `KeysetHandle`s (the reconstruction
`HpkeParameters` are asserted to match the `_RAW` template in `PublicKeyBundleTest`). Because the bundle
bytes are hashed into `NodeId`, every node re-derives a different id (breaking, § above), so all markers
bumped in lockstep: `SERVICE_NAME` `.v8 → _knitmesh3._tcp` (also adopting the Apple-`WiFiAwareServices`
`_name._proto` form — name label ≤15 chars, `_tcp` matching the NDP's TCP data path; the trailing digit is
the version marker now), BLE `SERVICE_UUID`
`0xFE31 → 0xFE32`, `Protocol.VERSION` `2 → 3`, DB `version 21 → 22` (destructive wipe clears stale pins +
old-format custody — the **last** pre-launch destructive bump, before the production reset to the v1 launch
baseline; see `docs/ARCHITECTURE.md` §9 for the migrate-forward posture). The keypair is untouched (only its
public-key *encoding* changed). Golden
vectors (`GoldenVectorTest`) pin the definite-length bytes of every wire type + the raw-key bundle so a
future iOS codec has byte-exact fixtures. Also bundled: the two-way responder HELLO (`LinkHandshake`) so a
link's peer identity is named over the socket, not parsed from the discovery advert. That HELLO was itself
unauthenticated, a claim and not a proof, until the link proof (ADR 2026-11.264w, the precedent below).

**Precedent — an additive crypto-scheme bump (`EncEnvelope.v` 1 → 2, the DM epoch ratchet).** The whole
forward-secrecy scheme (`docs/FORWARD_SECRECY_RATCHET.md`) shipped without touching a discovery marker,
`Protocol.VERSION`, or any v1 byte: `EncEnvelope` gained the nullable `r: RatchetHeader?` (rule 1 — its
`@ByteString` fields live inside the new `RatchetHeader`/`RatchetInit` types, honoring rule 1's
exception), `ProfileContent` gained the nullable `prekey: PrekeyInfo?`, `MessageContent` gained the
nullable `ctl` marker *inside* the ciphertext (same schema version — additive there too), and
`Protocol.CAP_RATCHET` took the next capability bit. A v1-era build decodes a v2 envelope fine
(`ignoreUnknownKeys` drops `r`), rejects it at the **version gate** (rule 5: drop-locally + count,
still relay/carry — `canCarry` never looks at `v`), and keeps custodying it for peers that can read it.
The v2 fixtures ride alongside the untouched v1 golden vectors in `GoldenVectorTest`; the
old-decoder-ignores-`r` behavior is pinned in `WireSerializationTest`. Senders gate on the peer's
pinned profile carrying **both** `CAP_RATCHET` and a `prekey` (one signed frame — no stale-capability
window), so a v2 frame is only ever addressed to a build that can open it.

**Precedent — extending an UNRELEASED version instead of bumping (the group sender-key ratchet
folded into v2).** Version numbers are only spent when a build that understands the old meaning has
shipped; the v2 crypto scheme never left this branch, so the group scheme
(`docs/GROUP_FORWARD_SECRECY.md`) rides the SAME `EncEnvelope.v = 2` rather than minting a v3 — the
two forms split on addressing (a DM carries `r`, a group frame the new nullable
`g: GroupRatchetHeader?` — two plain ints, no `@ByteString`), and `MAX_SUPPORTED_VERSION` stays 2.
Likewise `Protocol.CAP_RATCHET` covers both forms (they ship together; a second bit would never vary
independently) and the group state tables ride the same unreleased DB v2 migration. The additive
fields still follow rule 1: `MessageContent` gained the nullable `gk: GroupKeyPayload?` + three ctl
values *inside* the ciphertext (`CTL_GROUP_KEY`/`_REQ`/`_ACK` — legal precisely because unknown ctl
values were already consumed as silent no-ops), and `GroupInfo` gained the nullable `departed` list
(the roster-integrity phase). The epoch seeds themselves never touch a new wire surface: they ride
*inside* ordinary v2 DM ctl frames, which v1 relays already custody (the ADR 016 argument
re-applied — a new frame type would not be custodial to old builds). Senders gate the group form on
**every** other member's pinned profile carrying `CAP_RATCHET` + a prekey; any ineligible member
demotes that message to v1, so a ratcheted group frame is only ever addressed to a roster that can
open it. **The rule this precedent adds: released version numbers are append-only; unreleased ones
are still yours to edit.**

**Precedent — the third additive `MessageContent` change (sealed receipts/reactions, ADR 018).**
No new wire surface at all: `MessageContent` gained the nullable `ack: String?` and
`rp: ReactionPayload?` plus two ctl values (`CTL_RECEIPT = 5`, `CTL_REACTION = 6`) — all inside the
ciphertext, legal because unknown ctl values are consumed as chain-advancing silent no-ops (pinned by
`anUnknownCtlCodeAdvancesTheChainAndDoesNothing`), and byte-invisible on ordinary messages
(`encodeDefaults = false`; pinned by `aPlainMessageEncodingIsByteIdenticalWithTheNewFieldsDefaulted`).
The cleartext `receipt`/`reaction` frame types stay accepted inbound forever; `ReactionPayload` is
field-compatible with `ReactionContent` (same CBOR — `GoldenVectorTest` pins both, retraction form
included). One semantic split rides on the ciphertext boundary rather than any wire field: carriers
vaccine-purge on a cleartext receipt exactly as before but cannot on a sealed one, and the custody
rule keys on that form (a property of the frame bytes, identical at every node) — see
`docs/ENCRYPTED_RECEIPTS_REACTIONS.md` §4 for why that stays ADR 006-convergent.

**Precedent — the spool plane's first mesh-wire field (`GroupKeyPayload.gr`, group scopes / M4).** The
Internet plane got its DM half (`docs/SPOOL_PROTOCOL.md`) with *no* mesh wire change at all; group
scopes need exactly one, and it is additive: `GroupKeyPayload` gained the nullable
`gr: GroupRootPayload?` — the shared group root the group scope id and seal keys derive from
(SPOOL_PROTOCOL §3.2/§3.3). It rides the **existing** `CTL_GROUP_KEY` ctl DM rather than a new frame
type or a new ctl value, for the ADR 016/018 reason a third time over: `isCustodial` is a fixed list on
deployed builds, and the root is precisely the thing that must survive store-and-forward to reach an
offline member. `GroupRootPayload` is its own type because its `root` is `@ByteString` and rule 1's
exception keeps those non-default — the `GroupSeed`/`RatchetInit` shape. Two consequences worth pinning:
a distribution may now carry `keys` **empty** with only `gr` set (a member that holds a root but has
never sealed a group frame), which is byte-legal and is why `GoldenVectorTest` pins that exact fixture
alongside the seeds-and-root one; and an old build decodes the ctl, ignores `gr`, and still advances the
DM chain as the pinned silent no-op. No discovery marker, no `EncEnvelope.v`, no `MessageContent.v`, and
no new ctl value is spent. The DB **does** bump (v2 → v3, the `group_roots` table) — local state only,
with a tested `KnitMigrations` entry.

**Precedent — a whole milestone that touches no mesh wire at all (attachments over spools, M5).** The
spool plane's second feature milestone shipped image bytes across the Internet and added **no** field, no
`type`, no ctl value, no capability bit, and no DB migration. Worth recording precisely because the
default expectation is the opposite: every earlier plane milestone bought its capability with a wire
change. What made it unnecessary is the DB v19 precedent above — `ChatContent.attachmentHash` /
`attachmentMime` already ride in cleartext on E2E frames so a blind carrier can custody the image, and
that is exactly the reference an Internet fetcher needs too. (Since ADR 035 the mime half is gone and the
fetcher resolves the type from its own decrypted row; the *hash* is still the whole reference it needs.) The attachment's *size* never had to join
them, because the spool reports its chunk count. Everything new lives in the client↔spool record layer
(`docs/SPOOL_PROTOCOL.md` §7.3), which has its own additive rules and its own vectors, so `GoldenVectorTest`
is untouched and only `ScopeVectorTest`/`SpoolRecordsTest` gained rows — regenerated together, and
independently re-pinned by `knit-spool`'s `SpecVectorTest`. *Metadata cost:* unchanged on the mesh; on the
Internet plane a spool learns a scope holds an object of roughly `total × 48 KiB` (SPOOL_PROTOCOL §10),
which is stronger than the frame signal and is why the byte quota is per scope.

**Precedent — the fourth additive `MessageContent` change, and the second use of the DB v19 field reuse
(sealed profile updates, ADR 020).** `MessageContent.pr: ProfilePayload?` under a new
`ctl = CTL_PROFILE (8)`. Rule 1: nullable, absent from every frame that does not set it, so no existing
golden vector moved. Ctl `7` stays **reserved** for `CTL_SCOPE_CONFIG` and is named in code so it can
never be recycled. No `EncEnvelope.v` bump, no `MessageContent.MAX_SUPPORTED` bump, no capability bit
(`CAP_RATCHET` already gates it, the ADR 017 precedent), no DB change — an old build consumes the
unknown ctl as the pinned chain-advancing silent no-op.

The carrying chat frame additionally sets the already-existing `ChatContent.attachmentHash` /
`attachmentMime` to the sender's **avatar**, which is the DB v19 precedent above applied a second time:
the field's meaning ("the content address to pull for this message's image") is unchanged, an old peer
ignores it, and it is what lets a blind carrier custody an avatar and the Internet plane fetch one with
no avatar-specific code. *Metadata cost:* a carrier learns this control frame carries an image of roughly
avatar size — the same cost DB v19 already accepted for attachments, and strictly less than the cleartext
`profile` frame it replaces, which floods the name and avatar hash in the clear to everyone.

What did **not** move, and why it is worth recording: group photos needed no wire change at all.
`groupupdate` already carries `GroupInfo.photoHash` in cleartext and is already scope-eligible, so only
the client's attachment-reference reader had to learn about it.

**Precedent — the DB v19 field reuse a third time (inline delivery acks, ADR 054).** `MessageContent.acks`
— the batched-receipt list — populated on a **plain** sealed DM chat, not only on a `CTL_RECEIPT`, so a
reply carries the receipts its author owes the recipient in place of a standalone tick. The field's
meaning ("frame ids this frame acknowledges") is unchanged; the sender attaches it only toward a pinned
profile carrying `Protocol.CAP_INLINE_ACK = 0x40` (the next append-only bit), and an older receiver — which
reads `acks` only on a ctl frame — is never sent one and still gets the standalone tick, so nothing degrades
even if the gate is wrong. No `EncEnvelope.v` or `MessageContent.MAX_SUPPORTED` bump, no ctl, no DB change,
no golden vector moved (`ProtocolTest` round-trips `LOCAL_CAPABILITIES` symbolically). *Metadata cost:* none
on the wire — ~23 B per ack inside the ciphertext, which is what keeps it off a carrier's view.

**Precedent — the fifth additive content change, splitting a field's two jobs (profiles on the spool
plane, ADR 022).** `ProfileContent.version: Long?`. Rule 1: nullable, absent from every frame that does not
set it, so `profileContent`/`profileContentPrekey` did not move and only a new `profileContentVersion`
vector was added. What makes it worth recording is *why* the field exists — the envelope `sentAt` was doing
two incompatible jobs at once. It was the profile's LWW version **and** the frame-global custody expiry key
(`sentAt + ttl`, ADR 006), so a profile nobody had edited for a day was refused as dead on arrival and left
custody entirely: invisible to a radio late joiner, and unavailable to the Internet plane, which can only
seal what custody holds. Splitting them lets `sentAt` be a publish stamp refreshed every 12h while `version`
stays the ordering key.

The compatibility shape is the reverse of the usual one and worth reading before the next such split: a
*new* build reads `content.version ?: env.sentAt`, which is exact for an old peer because `sentAt` is
precisely what the version used to be. An *old* build has no such fallback — it reads the publish stamp as
the version, so its watermark jumps ahead and it then rejects sealed `CTL_PROFILE` updates whose
`payload.version` is the real (smaller) number. Additive on the wire, then, but not symmetric in behaviour;
it was taken while the plane is still testers-only.

**Precedent — the sixth additive content change, batched sealed receipts (`MessageContent.acks`,
ADR 033).** Rule 1: nullable, absent from every frame that does not set it, so no existing golden vector
moved — `messageContentReceipt` (the single form, previously unpinned) and `messageContentReceiptBatch`
were added, and `aPlainMessageEncodingIsByteIdenticalWithTheNewFieldsDefaulted` is the executable rule-1
proof extended to cover it. No new ctl value (the batch rides `CTL_RECEIPT = 5`), no version bump, no
capability bit, no DB change. Why it exists: the sealed group tick escalates into custody when its author
is absent (ADR 033), and per-message custodied ticks would cost roster × messages custody frames — the
batch makes it one frame (and one chain key) per (member, author). The asymmetry, recorded: a ratchet-era
build without the field decodes the batched frame, reads `ack == null`, and applies nothing — the pinned
chain-advancing no-op, acceptable only because the whole sealed-ctl era is on the unreleased v2 train
("released version numbers are append-only; unreleased ones are still yours to edit"). The receiver
applies `ack` plus `acks` per id under the forged-ack guard, `distinct`, bounded at 2× the send cap.

**Precedent — a second whole feature that touches no wire at all (voice notes, ADR 034).** After the M5
attachments milestone above, this is the second time the expected wire change turned out to be unnecessary,
and for the same underlying reason — so it is worth stating as a rule rather than a coincidence. A voice
note is an ordinary attachment carrying an audio MIME: `ChatContent.attachmentMime` /
`MessageContent.attachmentMime` already exist and already ride (the cleartext half only until ADR 035
withdrew it — see the un-populating precedent below), and *populating an existing field in a new
case is additive, not a rule-2 repurpose* (the DB v19 precedent, applied a fourth time — the field's
meaning, "the content address and type to pull for this message", is unchanged). No field, no `type`, no
ctl value, no capability bit, no `EncEnvelope.v`, no `MessageContent.v`. `GoldenVectorTest`,
`ScopeVectorTest` and `SpoolRecordsTest` are all untouched, which is the executable proof.

What *could* have been spent and deliberately was not: a nullable duration and waveform on
`MessageContent`, which rule 1 would have permitted. Both are instead derived from the audio bytes on
**each** side (`VoiceAudio`, run by the sender at ingest and by the recipient in
`InboundPipeline.onObtained`) and stored in local-only columns at DB v5. The argument generalizes: when a
value is a pure function of bytes both ends already hold, deriving beats carrying — the two ends then agree
by construction instead of one trusting a number the other sent, and nothing new leaks to a blind carrier.
The same reasoning kept a quoted voice note's label out of `ReplyRef`: it rides the existing free-text
`snippet` instead, at the honest cost of appearing in the sender's locale. *Metadata cost:* unchanged in
kind, new in content — an `audio/aac` MIME tells a carrier that a message is a voice note, and
its size implies rough duration. (ADR 035 has since withdrawn the MIME half of that, and corrected the
"and a spool" claim — a spool never saw the field. The size half stands.) The DB bumps (v4 → v5) are local only, with a tested `KnitMigrations`
entry.

**Precedent — the first *un*-populating change (the attachment MIME leaves the frame, ADR 035).** Every
precedent above adds a field, a type, a ctl value, or starts filling an existing field in a new case. This
is the first that *stops* filling one: `MeshManager` no longer sets `ChatContent.attachmentMime` on a
sealed frame (`sendChat`, the `CTL_PROFILE` avatar hint, and the `resealAndFlood` retransmit), so a
DM/group frame names the ciphertext hash and nothing else. **The rule this precedent adds: un-populating a
nullable field is additive on exactly the same terms as populating it — the DB v19 precedent run backwards
— provided every deployed reader already tolerates its absence.**

That proviso is the whole of the argument, and here it is discharged rather than assumed. The field keeps
its name, type and meaning, so rule 2 holds and nothing mis-decodes; `encodeDefaults = false` simply omits
the key, so the frame gets *smaller*. On the receive side the sealed copy always won already —
`InboundPipeline.plaintextContent` substitutes `MessageContent.attachmentMime` over the cleartext shell
before the row is written — so an old build types its row, its bubble, its chat-list preview and its
notification stand-in exactly as before. Custody denormalizes `attachmentHash` only; the content digest
folds ids, not payloads; `onCarriedFrame`'s eager blob pull reads the hash. The one non-recipient reader,
`ScopeAttachments.refFor`, already yields a null mime for a `groupupdate` group photo and `ScopeSync`
already reads `ref.mime ?: FALLBACK_MIME` — so the sealed `chat` shape converges on a path that has been
live and tested since M5, and adds no branch anywhere.

Deliberately **not** spent: a generic constant in place of the mime. That would change the field's meaning
from "the type of the referenced blob" to "a placeholder", which *is* a rule-2 repurpose and would need a
new field — besides costing bytes on every attachment frame to say nothing. The `CTL_PROFILE` avatar hint
was nulled with the rest even though `AVATAR_MIME` is a constant that leaked nothing, because leaving it
as the only sealed frame still carrying a mime would have made mime-*presence* a new distinguisher between
a profile update and a user message.

No `EncEnvelope.v`, no `MessageContent.v`, no ctl value, no capability bit, no discovery marker, no DB
change. `GoldenVectorTest` does not move — its `chatContent` fixture is a *plaintext-room* shape (`body`
filled directly), and the room still fills the mime by design — and `ScopeVectorTest`/`SpoolRecordsTest`
carry no mime at all, so `knit-spool` needs no regeneration either. *Metadata cost:* strictly reduced on
the mesh, and **unchanged at a spool**, which never saw the field: `ScopeFrames.seal` seals the whole
`signed` blob, so the Internet plane's leak stays the §10 chunk-count/timing signal. What remains on the
radio is the size (an ~8 s voice note is a distinctive byte range), the fact that the frame carries an
attachment at all, the `FileHeaderWire.mime` on the blob transfer itself (out of scope, ADR 035), and — new
and unavoidable in a staged rollout — the fingerprint that `attachmentHash` without `attachmentMime` is a
patched build.

**Precedent — a third whole feature with no mesh-wire change (contacts at a distance, ADR 042).** Two
people who can only pass each other a short string out of band now pin each other's key and become
contacts, and — with the Internet plane on — end up with a working DM scope, and the mesh wire did not
move: no field, no `type`, no ctl value, no capability bit, no `EncEnvelope.v`, no DB migration. The
handshake is the existing sealed `CTL_PROFILE` DM (ADR 020) sent to a peer whose session does not exist
yet, so `ratchet.sealDm` runs the X3DH initiation off the card-pinned prekey and every deployed build
reads the frame. The new surface is (a) a **contact card** — the `knit-id:v1` QR payload as a signed,
versioned link with its own additive rules and golden vectors (`docs/CONTACT_CARD.md`, `ContactCardTest`)
— and (b) one new label family on the **spool** plane, `knit/scope/v1/pair/id` (SPOOL_PROTOCOL §3.5),
which added four `ScopeVectorTest` rows and moved none; `GoldenVectorTest` and `SpoolRecordsTest` are
untouched, and `knit-spool` needs no change. *Metadata cost:* on the mesh, none (a `CTL_PROFILE` is
wire-indistinguishable from any sealed DM); on the Internet plane, a pair scope's id is stable per pair
rather than per session era, bounded by the pending-plus-grace subscription window (§10.1), and the
identity-file compromise row in §10.3 narrows to *conversation* scopes.

**Precedent — the second additive crypto-scheme bump (`EncEnvelope.v` 2 → 3, ADR 059), the first
un-populated `@ByteString`, and the second unsigned frame form.** Three lessons for the next one. (1) A
scheme bump moves **every** equality branch with the constant: `InboundPipeline.decryptAndDeliver`'s DM arm,
`MeshManager`'s inline-ack give-back, and `ScopeFrames.eligibleForDm` — the spool plane would silently have
stopped carrying v3 DMs had that last one not been widened, and the group arms were deliberately *not*
widened (the group form stays v2). (2) "Omit a field" is not additive even behind a version gate when a
carrier decodes the type: `canCarry` decodes `ChatContent`, so a v3 envelope with no `nonce` would have
been refused custody by every fielded build — a per-build custody rule (ADR 006). The field stays required
and rides *empty*; `WireSerializationTest.everyOlderDecoderShapeDecodesAV3Envelope` decodes the real v3
output through the v1- and v2-era decoder shapes as the executable proof. (3) A plaintext schema that never
emits its version (`MessageContent.v` is elided while default) cannot gate anything, so the compact
plaintext is discriminated by the envelope version and reserves a label-0 version inside itself (plus
labels 12–13 for the additive follow-ons, padding and raw-seed group keys: a new label is additive under
`ignoreUnknownKeys`, a new *form* — the group form — is a new version, pinned by
`InboundPipelineTest.aV3GroupAddressedEnvelopeIsABadHeaderNeverAGroupFrame`). The
unsigned live-link tick is a *receiver-shape* rule, not a wire change: `WireEnvelope.sig` was already allowed
to be empty (`blobreq`); what is new is the one shape `verifyInbound` admits that way and the ordering that
keeps it harmless (before the plaintext branch, before the exists-gate, ctl-only after the open, outside the
reset heuristic). `FastFrameCodec` spent flags bit 4 for it — flag bits are append-only like tags and
capability bits, and a new one is only emitted behind a capability because old receivers drop it.
`GoldenVectorTest` gained seven vectors and moved none; `ScopeVectorTest`/`SpoolRecordsTest` untouched.
*Metadata cost:* none on the mesh (a v3 frame is one byte of version away from a v2 one); the unsigned tick
gives up Ed25519 non-repudiation for a frame that only ever says "delivered".

**Precedent: the `0x05` transcoded framing (ADR 060, 2026-08-29).** A transport-local re-encoding of the
*signed* bytes — integer labels, raw ids, the payload inlined — that is not a wire change *because the
receiver rebuilds the canonical CBOR byte-exact and verifies the original signature over it*: what is
signed, stored and relayed never changes, only what travels on two size-capped planes. Three rules made it
additive. (1) The rewriter is generic and path-scoped, so a key it does not know rides as text plus its raw
value — an older or newer build's additive field is passed through, never dropped (a typed mirror would have
made every new wire field a new capability bit). (2) Every transform is self-describing by CBOR major type
with a passthrough fallback, and the sender proves each frame reproduces before sending it, so a string the
schema cannot represent stays the string the signer signed. (3) Emission is capability-gated on an
advert-visible bit (`0x80`, the last one a BLE advert carries) while every receiver accepts every tag, the
`CAP_FAST_COMPACT` posture. Frozen with it: the schema-1 label table (six golden transcoded vectors +
the literal map in `FrameTranscoderTest`); the layout is versioned by *tag*, never edited. What it could not
reach — and the next break can (`docs/NEXT_WIRE_BREAK.md` item 8) — is the stored form: the 7-B empty nonce
in custody, the text ids inside sealed payloads, the millisecond clock. `GoldenVectorTest` moved nothing.

**Precedent: the `0x07` bound fragment, a framing tag for one plane with no fielded readers (ADR 2026-11.gsqu's Stage
5c-1 amendment, 2026-11-14).** The MeshCore plane's two-part room post, bound both ways: each part carries the first 8
bytes of SHA-256 over the other part's slice, and a receiver pairs a head and a tail only when each names the other, so a
stranger on the public Knit channel key cannot pair a fake with either honest part, whatever order a repeater delivers them
in. Additive because (1) it is a new **tag** in `FastFrameCodec`'s append-only registry, not a flag inside `0x04`: every
shipped reader on every plane (Wi-Fi Aware, BLE, Meshtastic LoRa) drops an unknown non-printable tag as `UNKNOWN_TAG` and
counts it, while a flagged `0x04` would have reached `parseFragment`, which reads every byte past the header as slice; (2)
only the MeshCore plane emits or reads it, and that plane is debug-only behind `BuildConfig.MESHCORE_PLANE`, so no fielded
build ever saw a MeshCore room post — which is also why the form could change in place (one-way binding to two-way, the
same day) and its vector be regenerated; (3) the slices are still a complete `0x03` / `0x05` / `0x06` frame, so what is
signed, stored and relayed never changes. Vectors: `vectors/lora-frag-v1.json` (`LoraFragVectorTest`); no other vector
moved. To agree with iOS before MeshCore reaches iOS (a paired change then, not now).

**Precedent: the DB v19 field reuse a sixth time — any emoji in a reaction (2026-09-01).** `ReactionContent.emoji`,
`ReactionPayload.emoji` and `ReactionV2.emoji` were always free-form text; populating them with a skin-tone,
flag or ZWJ sequence instead of one of six fixed glyphs changes nothing on the wire, and the `0x05`
transcoder passes the string verbatim (`pass("emoji", 2)`). The one new receiver rule is the rule-5 shape
applied to a *size*: an emoji over `TextLimits.REACTION` (32 UTF-16 units, ~2× the longest RGI sequence) or
blank applies nothing locally and counts `REACTION_REFUSED`, while custody, relay, fan-out and the ratchet
chain advance are untouched — `canCarry` never reads it, so the custody rule stays identical on every build
(ADR 006). Length-only on purpose: an emoji-class test would make an old build drop every emoji Unicode adds
after it shipped. No field, no `type`, no ctl, no capability bit, no DB change (`emoji TEXT` since v1);
`GoldenVectorTest` moved nothing (its 👍 fixtures are unchanged). *Metadata cost:* a room reaction's emoji
was already cleartext; a sealed reaction's size now varies by up to 61 B with the emoji (229 B → 261 B for
the longest sequence, two LoRa packets instead of one), a weak hint that a reaction is a sequence.

**Counter-precedent — the first feature since ADR 035 that *does* spend a field, and why (arbitrary files,
ADR 2026-09.qq2r).** Two entries above say the expected wire change turned out to be unnecessary. This one
says when it isn't, so the rule reads as a rule rather than as "never add a field". A file attachment is an
ordinary attachment with an arbitrary MIME — that half is free, exactly as ADR 034's audio MIME was — but it
also needs a **name**, and a name is not a pure function of bytes both ends hold. `%PDF-1.7…` does not say
`quarterly-report.pdf`. Derive-don't-carry has nothing to derive from, so `MessageContent.attachmentName` and
`attachmentSize` were spent, at compact labels **14** and **15** (12/13 stay reserved for `pad`/`gk`).

Both are nullable and omitted while null, so every prior `GoldenVectorTest` fixture is byte-identical — an
image or a voice note frame did not move, which is the executable half of "additive". `ScopeVectorTest` and
`SpoolRecordsTest` are untouched: the spool plane addresses attachments by hash and has never carried a type
at all.

Three constraints came with them, all worth keeping:

- **Sealed only.** `ChatContent` is unchanged. A filename is a *louder* signal to a blind carrier than the
  MIME ADR 035 deliberately removed — it is frequently the subject of the message — so it never rides
  cleartext. This is also what keeps `docs/NEXT_WIRE_BREAK.md`'s first parked item true: files are not
  offered in the Nearby room, so "a room attachment is an image" still holds.
- **Normalized at the decode boundary, not downstream.** `attachmentName` is open sender-supplied text that
  is drawn, notified and used as a default filename, so both decoders run `AttachmentName.sanitize` — path
  separators and every control *and Unicode-format* character out (the format category is where the bidi
  overrides live), capped, truncated through the stem so the extension survives.
- **`attachmentSize` is a label, never a bound.** It is what the bubble shows before the bytes land; the
  stored blob's own length supersedes it the moment there is one, and nothing allocates on it
  (`docs/SPOOL_PROTOCOL.md` C-4.5-8).

The send is gated on a new capability bit, `CAP_FILES` — a send-time input like `CAP_RATCHET`, because a
build without it drops both fields as unknown keys and renders an attachment it can neither name nor save.
Gate the *send*, not the affordance: hiding the composer's file item on the same bit made the feature
invisible for the whole rollout window, since the bit only arrives with the peer's next profile frame.
Capability-gating is legitimate *here* and forbidden for the `FileHeaderWire.mime` privacy fix for opposite
reasons: a peer that lies about `CAP_FILES` only breaks its own rendering, while a carrier that lies about a
privacy bit turns off someone else's protection.

**Precedent — the seventh additive `ProfileContent` change, and the first field that must ride *both* profile
paths (the "open to chat" flag, 2026-09-03).** `ProfileContent.openToChat: Boolean = false`,
`ProfilePayload.openToChat: Boolean = false`, and `ProfileV2` label **5**. Rule 1 by the *defaulted* route rather
than the nullable one, on purpose: `encodeDefaults = false` elides the key while false, so a profile that never
set it is byte-identical to one before the field existed (every existing golden vector stayed put; three new
ones — `profileContentOpenToChat`, `profilePayloadOpenToChat`, `messageContentV2ProfileOpenToChat` — were
added), an older peer's profile reads false, and a flip back to off propagates by *omission* — the same shape as
a newer profile carrying no `prekey` clearing the pin. A nullable tri-state would have bought nothing the
receiver does not coerce to false anyway, and a sender emitting an explicit `false` would have cost 12 B on every
profile from every new build forever. Not derivable (the ADR 066 rule inverted — nothing on either end can
compute someone's willingness), so it is carried.

What this precedent adds to the rules: **a presentation field goes on `ProfileContent`, `ProfilePayload` and
`ProfileV2` together.** The sealed `CTL_PROFILE` path (ADR 020) copies the whole presentation set under a newer
version, so a field carried by the cleartext frame alone would be silently reverted by the next sealed update;
and a v3 peer decodes the compact mirror, so a label left out of `ProfileV2` reads false there. The transcoder
(ADR 060) needed nothing: its schema-1 label map is frozen, and the flag rides as its text key plus `f5` (12 B,
only while true — `FrameTranscoderTest.anOpenToChatProfileRidesAsTextKeyPlusBooleanAndRebuildsExact`), which
`CoordinationPlaneSizeBudgetTest` now measures on its max-size profile and intro fixtures. No capability bit, no
ctl value, no `EncEnvelope.v` / `MessageContent.v` bump, no discovery marker. The DB bumps (v8 → v9, one
`peers.openToChat` column) — local only, with a tested `KnitMigrations` entry. *Metadata cost:* the cleartext
profile frame discloses the flag to a carrier exactly as it already discloses the status text beside it; the
sealed path hides an update from carriers for ratchet-capable peers, as for every other presentation field.

**Precedent — the eighth additive `ProfileContent` change, and the first by the *nullable* route (the bound
LoRa board, ADR 2026-09.26q3, 2026-09-05).** `ProfileContent.loraNode: Long? = null`, `ProfilePayload.loraNode:
Long? = null`, and `ProfileV2` label **6**: the Meshtastic node number of the board the phone currently holds,
so a contact's phone can line a post its own board heard on the radio channel up with this one. Nullable rather
than defaulted because 0 is not a node number and there is no value that means "none"; elided while unbound,
so every existing golden vector stayed put (three new ones — `profileContentLoraNode`, `profilePayloadLoraNode`,
`messageContentV2ProfileLoraNode`), an older peer's profile reads null, and a board handed on or unpaired is
unsaid by **omission** on the next profile — the prekey's shape. A presentation field, so it rides all three
layouts under the same LWW watermark (the open-to-chat rule above); the transcoder needed nothing (text key
plus a uint, 14 B at most, only while bound —
`FrameTranscoderTest.aBoundBoardProfileRidesAsTextKeyPlusUintAndRebuildsExact`), and
`CoordinationPlaneSizeBudgetTest` measures it on its max-size fixtures. No capability bit, no ctl value, no
version bump, no discovery marker. The DB bump (v9 → v10, which carries the whole bridge): `peers.loraNode` for the claim and
`messages.originPeerId` for the match a heard post made at ingest — local only, tested. *Metadata cost:* the
cleartext profile discloses the board's node number to a carrier; the board already broadcasts that number in
every `NODEINFO` on the public band, so a radio learns nothing new and a spool learns which board a Knit node
holds. The number is self-asserted and unsigned by the board, so a receiver treats a match as an attribution
and keeps the unverified styling — unless the next field lets it check one.

**Precedent — the ninth additive `ProfileContent` change (the bound board's signing key, ADR 2026-09.ggq4,
2026-09-05).** `ProfileContent.loraKey: String? = null`, `ProfilePayload.loraKey: String? = null` and
`ProfileV2` label **7** (`ByteArray?`): the Curve25519 public key the board signs under, base64 of the 32 raw
bytes on the two public layouts (the `pubKey`/`avatarHash` string convention, equality-safe on a data class)
and the raw bytes on the compact sealed one (its `avatarHash` idiom). Nullable, by the `loraNode` route;
elided while unbound *and* while the board's firmware does not sign, so a pre-2.8 user's profile is
byte-identical to before and every existing golden vector stayed put (three new ones —
`profileContentLoraKey`, `profilePayloadLoraKey`, `messageContentV2ProfileLoraKey`). A presentation field on
all three layouts under the same LWW watermark. The transcoder needed nothing (text key plus a 44-character
text string, `FrameTranscoderTest.aBoardKeyProfileRidesAsTextKeyPlusValueAndRebuildsExact`); the cost is
**54 B** on the cleartext profile while a keyed 2.8 board is bound, and `CoordinationPlaneSizeBudgetTest`
carries it on both max-size fixtures: the max-size profile transcodes to **432 B, still two LoRa packets at the
ESP32 cap** (16 B of headroom under the 448-B ceiling), and the max-size intro to 600 B, still three. The
intro's legacy `0x03` form is now 684 B, three bytes past the three-packet ceiling — a form the LoRa plane has
not sent since the ADR 060 flag-day (it transcodes unconditionally), so `anIntroFitsTheLoraHop` now measures
the form the plane sends. No capability bit, no ctl value, no version bump, no discovery marker.
The DB bump (the same v9 → v10): `peers.loraKey` for the claim and `messages.originSigned` for what a heard post's
signature proved at ingest, frozen beside `originPeerId` — local only, tested. *Metadata cost:* none new —
the key already rides every `NODEINFO` the board broadcasts on the public band, and on 2.8 the node number
the profile already carried *is* the CRC32 of it. What a receiver does with it: verifies a heard post's
XEdDSA signature (`mesh/crypto/XeddsaVerify`, over the firmware's own `from ‖ id ‖ portnum ‖ payload`) and
shows the post as that contact's, with a shield. What it proves is bounded: the *radio* named in the profile
transmitted the words — the frame's Ed25519 signature is what binds that claim to the identity — never that
the person typed them.

*Meaning note, 2026-10-30 (#243, ADR 2026-09.ggq4's amendment).* The field and every layout are unchanged; what
moved is **when a sender fills it**. It now carries the bound board's key whenever the board's node number is the
key's CRC32 (32 bytes, firmware 2.8's keygen binding), whether or not the board signs — 2.8.2 under its default
`COMPATIBLE` policy signs nothing, and the key is also what a contact's phone writes to its own board with
`add_contact` (ADR 2026-10.aajj) so a compact DM to us can be PKI-encrypted. A pre-2.8 board (a MAC-derived number)
still elides it, so its user's profile is byte-identical to before. Old receivers are safe: every shipped build reads
an unsigned heard post as `ORIGIN_UNSIGNED` whatever key the contact advertises
(`InboundPipeline.judgeMeshPostSignature` verifies only a post that carries a signature), so a key from a board that
does not sign never reads as a mismatch. The iOS port only round-trips the field and has no LoRa plane: nothing to
change there.

**Precedent — the first sealed-only presentation field, and the one exception to "all three layouts" (the supporter
badge, ADR 2026-10.r99s, 2026-10-14; spec `docs/SUPPORTER_BADGE.md`).** `ProfilePayload.badges: List<BadgeEntry>? =
null` and `ProfileV2` label **8**, each entry `{w, r}` (`@ByteString` on the named layout; `{1, 2}` raw on the compact
one): the issuer-signed credential's wrapper verbatim and the 16 random bytes its `sub` commits to. Rule 1 by the
nullable route — elided while the holder shows none, so every existing golden vector stayed put (two new ones,
`profilePayloadBadges` and `messageContentV2ProfileBadges`), and an old build skips the key. Rule 6 holds: both entry
fields are required, so an entry never encodes as `{}`. **Not on `ProfileContent`, on purpose**: the cleartext bootstrap
is 432 B of the 448-B two-packet LoRa ceiling (`CoordinationPlaneSizeBudgetTest` is unchanged), and every carrier keeps
the cleartext frame (ADR 2026-09.g64k), relays included. The rule above — a presentation field rides all three layouts
or the next sealed update reverts it — is about a field the cleartext frame sets and the sealed path would overwrite;
the inverse trap is the cleartext frame overwriting a sealed-only field. So a receiver keeps badges in a table of
their own (`peer_badges`, DB v22), replaced whole only by a sealed profile that passes the version gate (absent
clears) and **never named by the cleartext profile writer**, whatever its version. Don't move them onto `peers`, and
don't add a badge field to `ProfileContent` "for symmetry". No capability bit, no ctl value, no version bump, no
discovery marker; the transcoder never sees the sealed plaintext. *Metadata cost:* the field is inside the seal **and a badge change never moves the cleartext profile's
version**, but the sealed profile is not padded, so a carrier that can tell a sealed profile from other sealed DMs and
predicts its size from the cleartext profile it holds can see it is about 185 B larger while a badge is shown (padding
it to one size is parked as a follow-up). The version rule: it is published under a
sealed-only version past it (`badge_sealed_version`), since a cleartext version that moved with no visible field
changed would tell every carrier the holder shows a badge. Every peer with a DM session sees the holder's badge while
the holder shows it, and the holder chose that (opt-in, off by default). *Size:* one badge adds 185 B to a max-size compact sealed profile
(`SupporterBadgeSizeTest`).

**Precedent — the second sealed-only field, and the first claim with no capability bit (the MeshCore board's key, ADR
2026-11.gsqu's Stage 4, 2026-11-13).** `ProfilePayload.meshcoreKey: String? = null` and `ProfileV2` label **9**
(`ByteArray?`): the 32-byte Ed25519 public key of the MeshCore board the sender's phone drives, canonical padded base64
on the named layout (the `loraKey` convention) and the raw bytes on the compact one. Rule 1 by the nullable route,
elided while unclaimed, so every existing golden vector stayed put (two new ones, `profilePayloadMeshcoreKey` and
`messageContentV2ProfileMeshcoreKey`), and an old build skips the key (both layouts ignore what they do not model).
**Not on `ProfileContent`, on purpose, and not for size**: the cleartext frame floods eight hops and sits in every
carrier's custody and on every spool, and a key there would tie a Knit node id, already in clear BLE and Aware adverts,
to a radio identity whose own adverts flood the MeshCore network publicly and may carry a position. So the transcoder
never sees it, and a receiver stores it on `peers.meshcoreKey` (DB v36), written only by the sealed writer under the
version gate (absent clears) and never named by the cleartext writer, which carries it through on a `copy` of the row —
the badge's inverse-trap rule, met with a column the cleartext writer cannot reach rather than a table. **No capability
bit:** the key's presence is the claim of the compact DM door on that board, sent only while the sender's LoRa plane and
DM switch are on, a MeshCore board has reported a key, and the build reads a MeshCore DM (`MeshManager.bindMeshcoreDirect`,
which nothing binds until Stage 5). A bit beside the key would be a second statement that could disagree with it, and a
bit on the cleartext profile would announce to every carrier that its holder drives a MeshCore board. Validation is the
receiver's: a key that is not canonical, not 32 bytes, not an Ed25519 point or of low order drops the field alone
(`mesh/crypto/MeshcoreKey`), and, the profile being newer, clears a stored key; a wrong CBOR type at label 9 fails the
plaintext decode as any mistyped label does. No ctl value, no version bump, no discovery marker. *Version:* a claim
change moves only a sealed-only version past the cleartext one (`meshcore_sealed_version`, the badge's
`badge_sealed_version` rule), so a carrier never sees the cleartext version move with no field changed. *Metadata cost:*
inside the seal, and **to direct contacts only**: each recipient's sealed copy carries the key only if it is one (an
accept that is not a commons poster's automatic one, a verify, a DM written in; never the blocked), and every other
confirmed session — a stranger who DMed once, a blocked contact — gets the same version without it. A change in that set
mints a fresh sealed version while a key is claimed, since a receiver takes an equal version and a keyless copy must never
stand at a new contact. Every keyless copy of a version carries `MessageContent.pad` (`"p"` named, the reserved compact
label 12: zero bytes a reader discards, additive, vectors `messageContentV2ProfilePadded` / `messageContentProfilePadded`)
sized to the keyed copy's sealed length in its layout, so copy lengths never mark who is a contact. The accepted costs: a
contact learns the key only once a session is confirmed, and the burst a contact-set change mints still dates that the set
changed, never whose membership did. *Size:* 35 B on the compact sealed profile, 58 B on the named one. A routing hint only: no build
attributes an inbound DM by a board's sender prefix. Paired with knit-ios, which parses and keeps it apart.

**Precedent — a proof beside a sealed-only field (the MeshCore bind signature, ADR 2026-11.gsqu's Stage 5d, 2026-11-15).**
`ProfilePayload.meshcoreSig: String? = null` and `ProfileV2` label **10** (`ByteArray?`): the MeshCore board's RFC 8032
Ed25519 signature over `"knit-meshcore-bind/v1"` ‖ the sender's 16 raw node-id bytes ‖ `meshcoreKey` (`MeshcoreBind`),
canonical padded base64 on the named layout and 64 raw bytes on the compact one. Rule 1 by the nullable route, elided while
unclaimed, so every existing golden vector stayed put (new: `profilePayloadMeshcoreSig`,
`messageContentV2ProfileMeshcoreSig`, `messageContentProfileMeshcoreSig`, and `vectors/meshcore-bind-v1.json`), and an
older build skips it. **A strict decoder, on both layouts in one place** (`MessageContent.normalized`, which both decoders
apply): anything but the canonical spelling of exactly 64 bytes, or a signature beside no key, drops the field alone and
never the profile. A wrong CBOR type at label 10 fails the plaintext decode, as any mistyped label does. **It gates the
field beside it**: a 5d receiver stores `meshcoreKey` only when the key passes `MeshcoreKey` and the signature verifies
over the frame's authenticated sender (key checked first: Tink's cofactorless verifier accepts `R` = identity, `S = 0`
under a low-order key), and never stores the signature. Nothing has shipped with label 9, so a key without a signature is
dropped as a bad key is; this is the one place a field added later changes what an earlier field means, and it was
allowed only because no fielded build ever sent label 9 (it is debug-only behind `MESHCORE_PLANE`). Sent with the key or
not at all, to direct contacts only; every keyless copy is padded to the keyed length, now 102 B on the compact layout and
160 B on the named one (`MeshcoreProfilePad.MAX_PAD` 255). *Metadata cost:* inside the seal; the signature is a
transferable, permanent proof that node N runs MeshCore key K, to the same audience as the key (`SECURITY.md`). Paired
with knit-ios, whose brief gains the field, the strict decoder, the verify order and the vectors.

**Withdrawn precedent — the one `type` string minted since the v1 baseline (`meshpost`, ADR 2026-09.cf7a and
2026-09.7r4d, September 2026), taken back before it shipped (ADR 2026-09.26q3).** It was the first entry on
`isCustodial` since v1, and it is gone because of exactly the cost every earlier precedent had avoided:
`FrameType.isCustodial` is fixed on every build in the field, so a build without the type held none of those
rows while a build with it held them all — two nodes with continuously different live sets for the whole TTL,
the digest divergence ADR 006 exists to prevent. It was tolerable only behind the `BuildConfig.LORA_PLANE`
gate, and the redesign made it unnecessary: a post heard on the paired board's channel is now a local row, never
a frame, so nothing about it is custodied, fanned out or relayed. Three rules survive the withdrawal, and are
kept here because the next reader will meet the same fork. **A new custodial type is a flag-day, not an
additive change** — additive on the decoder, divergent on the digest, and only a gate that keeps it off shipped
builds makes the second half tolerable (`FrameType.isCustodial`'s kdoc says so at the line where someone would
widen it). `BuildConfig.LORA_PLANE` is no longer such a gate: the plane ships lit from 2.5.0 (ADR
2026-09.6gtm), so a future custodial type needs a gate of its own.
**A decoder flag day and a digest divergence are different things**: relaxing a required field to
optional makes an older build render less while still storing, digesting and relaying normally, and needs only
that a fleet reflash together, where a divergence needs a gate. And **a derived id is not a wire concern**:
`FrameId.forMeshPost` still hashes `(node, packetId)` so one packet is one row however often the board replays
it, and lives only in the local `messages` table now. The string itself is burned in the registry above.

**Precedent — a new attachment *kind* that spends no field (link-preview cards, ADR 2026-09.n752).** A
card the sender fetched rides as a content-addressed blob under one new MIME value,
`application/vnd.knit.link-preview`, inside the existing `attachmentMime` — sealed in `MessageContent`
(compact label 4, a plain string either way) for a DM or group, in the clear on `ChatContent` in the Nearby
room — plus one capability bit, `CAP_LINK_PREVIEW = 0x400`, gating whether a DM/group send attaches one.
The container (`mesh/protocol/LinkPreviewBlob`) has its own golden vectors (`linkPreviewBlob`,
`linkPreviewBlobTextOnly`) and follows rule 1 itself — every field after `url` nullable or defaulted, the
one `@ByteString` nullable — with `v` **required and always emitted**, because an elided version cannot
gate and a decoder must refuse a layout it does not know rather than mis-read it (a new form mints a new
MIME). No field, no `type`, no ctl, no version bump on any layer, no DB change; every prior golden vector
unmoved. One assumption is withdrawn rather than a rule added: the Nearby room now originates a second
attachment kind, so "a room attachment is an image" no longer holds (`docs/NEXT_WIRE_BREAK.md` item 1 keeps
the field it wanted to drop load-bearing) and `MeshBlobStore.saveIncoming` opens a card instead of skipping
it. *Metadata cost:* a room card is cleartext to every carrier — title, description and picture — exactly as
the room body beside it already is; a DM card is "~N opaque bytes" like a photo, its type sealed; and the
sender's own IP reaches the linked site before the send, which is the setting's disclosure and the reason it
defaults off.

**Precedent — the first `type` string added since the v1 baseline that shipped (`commons`, the spool commons'
post, spec §7.4, September 2026), and why it is not the `meshpost` mistake.** It is added as
**non-custodial**: `FrameType.isCustodial` is untouched, so no build in the field holds a row an older build
would not, and the digest rule ADR 006 protects is untouched with it. What makes that honest is where the
frame lives — on the spool that runs the room, sealed under the room's key, entering the app through the
Internet plane's own door and never `originate`d, custodied or relayed. A stray copy on a radio (a member
re-flooding by hand) is an unknown type to an older build and an ignored one to a newer: both decode it,
both relay it (rule 5 — a version or type gate is a delivery gate, never a relay gate), neither delivers it,
and `dispatchByType` names it explicitly so the `else` stays for types nobody has minted yet. The payload
(`CommonsPost`, golden vectors `commonsPost`/`commonsPostFull`) wraps an ordinary `ChatContent` behind the
room's 32-byte scope id: the seal's aad already binds the *blob* to its scope, but the signed bytes are what
a member of two rooms could re-seal from one into the other, so the room is named inside the signature too
and refused on open when it does not match. Authentication is the frame signature against the **pinned**
key like every other frame (members' `profile` frames ride the same scope and pin them), and `enc` stays
null — every member shares the room key, so there is nobody to seal for, exactly the broadcast room's shape.
*Metadata cost:* none on the radios, which never see one; to the spool, one more opaque blob in a scope it
already cannot read.

**Precedent — the commons' follow-ons (`CommonsPost.reaction`, `ChatContent.attachmentKey` and
`attachmentName`, ADR 2026-10.xhfr, October 2026).** Three nullable fields, each elided when absent, so
`commonsPost`/`commonsPostFull` and every `ChatContent` fixture stayed put and `vectors/wire-v1.json` only gained
`commonsPostAttachment` and `commonsReaction`. `CommonsPost.chat` became nullable to carry exactly one of a chat and a
reaction: the decoder that predates it fails on a post with no `chat` and the member quarantines that blob, which is
rule 5's outcome (delivered by nobody, an older room's fold left to its own accounting) and the reason no reaction can
render as an empty bubble on an old build. The two `ChatContent` fields are cleartext only inside a commons' seal and
read only there: a Nearby room post carrying either has the field dropped on delivery, so the room stays key-less and
nameless by design. *Metadata cost:* none on the radios; to the spool, nothing — the post is sealed under the room's key,
and a keyed attachment's address is its ciphertext's, which correlates with nothing outside the room.

**Precedent — the spool plane's second mesh-wire field (`GroupKeyPayload.group`, the founding roster on the
seed, ADR 2026-09.mjaj, 2026-09-18).** The `gr` precedent above, applied once more to the same payload:
`GroupKeyPayload` gained the nullable `group: GroupInfo?` — the roster half of the row (`toFoundingInfo`: id,
members, departed, creator, name; never the photo) — on every `CTL_GROUP_KEY` the one builder emits. It exists
because a member reachable only over a relay has a DM scope that carries the seed and a group scope that
derives from the root inside the seed, and the roster rode only the group scope: the seed parked for want of
the row, the root was refused for want of the roster, and the roster could not be pulled for want of the root
(work item #47). Now a member with no row pins the group from the seed through `reconcileGroup`'s one door,
with `vetRoster`'s derivation check unchanged. Rule 1: `GroupInfo` is a plain data class with no `@ByteString`,
so it nests as a nullable field; elided when absent, so every existing fixture stayed put and `GoldenVectorTest`
gained `groupKeyPayloadRoster` (seeds, root and roster together); an older receiver ignores it and parks the
seed as before (`WireSerializationTest.aPreRosterShapedDecoderIgnoresTheSeedsFoundingRoster`), and an older
sender's seed decodes here with `group` null. No discovery marker, no `EncEnvelope.v`, no `MessageContent.v`,
no ctl value, no capability bit, no DB change — the compact v3 layout never carries `gk`, so it needed nothing.
*Metadata cost:* none — the roster rides inside the DM ratchet ciphertext, so a carrier or spool sees roughly
330 more bytes of ciphertext at the roster cap, and the one reader is the member the seed is addressed to, who
is in the roster it names.

**Precedent — the first capability bit Android never claims (`CAP_DOORBELL = 0x1000`, companion change A4 for the
iOS port, ADR 2026-09.dqvb).** A node that serves a GATT doorbell (a writable characteristic,
`f34c056b-5830-4243-a888-01f92f49e446`, in a primary `0xFE30` service) sets the bit in its HELLO, and the
Bluetooth transport writes that characteristic after the frames it sends on the link. iOS resumes a suspended app
for that write and not for L2CAP data. Every other bit is a feature a build implements, so every local build
claims it. This one describes the platform, and `LOCAL_CAPABILITIES` must never carry it (`ProtocolTest` pins
both). It is read from the HELLO's copy only, by the transport only. It sits above the advert's eight bits, so no
advert shows it. The port sets it in the HELLO alone, from the radio that serves the doorbell, never in its
signed profile, and nothing here reads it from one. An
older Android build ignores the bit, and the iPhone then simply sleeps through its frames. No field, no `type`, no
ctl, no version bump, no discovery marker, no DB change, and every golden vector is unmoved. The two GATT UUIDs are
pinned in `DoorbellPolicyTest` beside it: the characteristic is law from the first build that rings it.

**Precedent — the first field added to a link record (`FileHeaderWire.size`, the stream's length, ADR
2026-10.y9qh, #115).** The `FILE_HEADER` record carries JSON, not CBOR, under its own config
(`ignoreUnknownKeys = true`, `encodeDefaults = true`, `LinkFraming.kt`), so rule 1 holds only by its second half:
a null is not omitted here, it goes out as `"size":null`. The field is additive because every reader skips a key
it does not know — every Android build since before v2.0.0, and the iOS port's `Decodable` header (its
`LinkTests` pin an unknown key; it discards file records until it takes attachments) — and because the sender
always fills it. A `size` that will not decode costs the label, never the file: a failed header decode aborts the
transfer behind it, so `decodeFileHeader` falls back to the three routed fields. No capability bit (the size gates
nothing, trusts nothing and hides nothing — a label, never a bound, like `attachmentSize`), no version bump, no
discovery marker, no DB change. `vectors/keyed-v1.json` gained a `fileHeader` record and moved nothing.
*Metadata cost:* none new — the chunk lengths on the link already sum to the size, and a carrier that pulls the
blob holds every byte of it.

**Precedent — a resume offset on both ends of a blob transfer (`BlobReqContent.offset`, `FileHeaderWire.offset`,
ADR 2026-10.wtyc, #116).** The ask is CBOR, so rule 1 holds as written: the null is omitted, a plain ask is the
bytes it always was (`blobReqContent` did not move), and every reader — older Android builds, the iOS port's
`CBORFields` — skips the key and serves the whole file. The header is the link JSON with `encodeDefaults = true`,
where `size`'s route ("the sender always fills it") does not fit a field that is usually absent; the field carries
`@EncodeDefault(EncodeDefault.Mode.NEVER)` instead, which overrides the config, so a whole-file header is
byte-identical to every earlier build's (`fileHeader` did not move) — the first link field that is omitted rather
than written as null. Rule 2 fixed the arithmetic: `size` had shipped as "the bytes that follow", so it stays the
tail's and the whole is `offset + size`; redefining it as the blob's length would have been a repurpose. Where the
two header fields part ways is what a bad value costs: `size` is a label and fails alone (#115), the offset says
where the bytes go, so one that will not decode refuses the file (`FileHeaderCore` carries it). No capability bit:
only a build that reads the header's offset asks with one, and an older holder answers with a whole file the asker
takes as before. No version bump, no discovery marker, no DB change; `vectors/wire-v1.json` gained
`blobReqContentResumed` and `vectors/keyed-v1.json` `fileHeaderResumed`, and nothing moved. *Metadata cost:* the
offset tells each asked neighbour how much of the blob the asker holds — progress, never content.

**Precedent — a holder query and its answer (`blobhave` / `blobhas`, `CAP_BLOB_HAVE` 0x2000, ADR 2026-10.6e5t).**
Two new `type` strings with content classes of their own, so rule 3 holds and nothing was repurposed. Both are
unsigned and `relay = false`, the third and fourth unsigned shapes after `blobreq` and the v3 tick, and neither is
custodial, replayable or flooded (`isCustodial` stays the fixed list; `FrameTypeTest`). An older build refuses either
as an unsigned frame, and would spend a key request on one from an unpinned sender, so the asker queries **only** a
neighbour whose link (HELLO or Wi-Fi Aware SSI) carries the new capability bit: the `CAP_FILES` argument, a receiver
that consumes a frame silently strands the sender's wait. The bit sits above the BLE advert's 8 and is read only from
the link's copy. Every build sets it and answers, and only the asking is gated (`BuildConfig.BLOB_QUERY`), so a mixed
fleet answers whoever asks; the asking ships on in release since 2026-10-08. `BlobHasItem.state` is an always-encoded int. A
state a reader does not know is never taken for HAVE, which makes the reserved `PARTIAL` (4, with `held`) additive
later. Its serve still needs a request-side gate (`BlobReqContent.end`), never the bit alone. The fast codecs were
not touched: `FastFrameCodec`'s dictionary and `FrameTranscoder`'s type codes are frozen, and these types ride
links only. No version bump, no discovery marker, no DB change. `vectors/wire-v1.json` gained `blobHaveContent`,
`blobHasContent` and `blobHasContentReserved`, and nothing moved. *Metadata cost:* an answer tells a linked
neighbour which of the asked blobs this phone holds, exactly what serving its `blobreq` already told it. The `load`
says how many files it is feeding, never to whom.

**Precedent — a capability bit, a HELLO field and a link record tag it gates (`CAP_LINK_PROOF` 0x40000, the HELLO's
`n<nonce>`, `PROOF` tag 8, ADR 2026-11.264w; knit-ios #25 is the paired change).** A link proves the node id its
HELLO claims. Three additive pieces, each under the rules above:

- *The bit* is a feature every build implements, so `LOCAL_CAPABILITIES` carries it (0x42FFF): it rides the HELLO, the
  signed profile and the Wi-Fi Aware SSI, above the BLE advert's 8 bits. The profile's copy is the trust input (signed,
  so only its author can drop it); the HELLO's is authenticated only on a link that proved itself, whose transcript
  covers both HELLOs. A receiver writes a peer's stored capabilities only from a profile no older than its stored
  presentation version, and a build republishes its profile as an edit when its capabilities change, so an older
  frame can never take the bit back.
- *The HELLO's fourth field*, `n` + 32 lowercase hex digits (16 CSPRNG bytes, fresh per connection attempt), present
  exactly when the caps carry the bit. Every Android build since v2.0.0 reads fields 0-2 (`Protocol.parse`,
  `ProtocolTest`), and the iOS port's `Hello` the same. Field 3 is a nonce only in that exact form; anything else is
  no nonce, and a bit-carrying HELLO without one is a failed proof. `Protocol.advertise`, which is also the SSI whose
  `|d<digest>` `NanCueCodec.parseSsiDigest` finds by its last `|d`, never carries it.
- *The record*, tag 8, written **only** toward a peer whose HELLO carries the bit: every shipped build throws on an
  unknown tag (`LinkFraming.read`) and drops the link, the `CAP_FILES` argument in record form. Its payload is fixed
  at 128 bytes (`sigPub ‖ hpkePub ‖ Ed25519 signature`) over `"knit/link/v1/proof" ‖ role ‖ u32be(len) ‖ helloD ‖
  u32be(len) ‖ helloR`, the HELLOs as the bytes that crossed the link. One on a live link is ignored like a stray HELLO.

A link where either HELLO lacks the bit is legacy and links unproven exactly as before, so v2.10.1 and earlier keep
linking. The direct-link plane carries the bit and a nonce in its HELLO but writes no record: its lane keys already
bind both ids (ADR 2026-10.a5yj). No `type`, no version bump, no discovery marker, no DB change. `vectors/keyed-v1.json`
→ `link` gained `helloProofDialer`, `helloProofReply`, both transcripts, `proofDialer`, `proofResponder` and
`proofRejects`; `link.hello` (caps 0x9) and everything else did not move. *Metadata cost:* a proven link tells its peer
our two public keys, which our signed profile already publishes to everyone; the nonces say nothing.

**Precedent — a capability bit, an advert flag and two link record tags written only to a peer whose advert carries
the flag (`CAP_LINK_SEAL` 0x100000, `FLAG_LINK_SEAL` 0x10, `KEY_SHARE` tag 10, `SEALED` tag 11, ADR 2026-11.8mhs;
knit-next #286, knit-ios #51).** A link between two builds carrying the bit runs an ephemeral X25519 exchange and
carries everything after it inside AES-256-GCM frames. The pieces, each additive:

- *The bit* rides the HELLO, the profile and the Wi-Fi Aware SSI (`LOCAL_CAPABILITIES` 0x1C2FFF), only beside
  `CAP_LINK_PROOF`. The profile's copy decides nothing.
- *The advert flag* is the flags-byte rule above. On Wi-Fi Aware, whose SSI has no flags byte, the bit in the SSI's caps
  plays its part.
- *The records.* A link's **first record is something other than a HELLO only toward a peer advertising the flag**
  (or, on Wi-Fi Aware, whose SSI carries the bit): every shipped build throws on tags 10 and 11 (`LinkFraming.read`
  knows 1-8 in v2.11.0, 1-7 before) and drops the link. This is new: before it, every link opened with a HELLO and the
  gate for a record was always the peer's HELLO. Here the gate is the advert the dial is made from, because the
  record comes before any HELLO. `KEY_SHARE` is exactly 32 bytes; `SEALED` is `[0x0B][u32be len][ct ‖ tag]`, `len`
  17..65,552, checked from the header before the payload. Tag 12 stays unknown.
- *The transcript.* The PROOF inside the seal signs `"knit/link/v2/proof" ‖ role ‖ eD ‖ eR ‖ …`; a plain link keeps the
  v1 transcript byte for byte, because v2.11.0 verifies it.

A stale flag (a peer that downgraded inside the presence linger) costs one dial: the old build throws on tag 10 and
closes, which the dialer reads as no reply. A plain-form link between two builds carrying the bit is refused, so a
stripped flag alone gets no link rather than a plain proven one (stripping the HELLOs' proof bit too is the legacy pose
that ADR 2026-11.264w's R1 and R4 bound). Links with v2.10.x and v2.11.0 are untouched: they never see the
flag, never get the records, and link exactly as before. Direct links never seal and run no `KEY_SHARE` (their lane is
already encrypted). No version bump, no discovery marker, no DB change. `vectors/keyed-v1.json` → `link.seal` was added
and nothing moved. *Metadata cost:* none new; a listener now reads two random public keys, then ciphertext, sizes and
timing, instead of the HELLO, PROOF, DIGEST and frames.

**Precedent — a receiver's progress report (`blobprog`, under `CAP_BLOB_HAVE`, ADR 2026-10.nsr7).** A third type under
the holder query's bit, with no bit of its own: none of 6e5t or this had been pushed when it was added. It is unsigned and
`relay = false` like the query, and goes only to a neighbour whose link carries the bit. A build without the type
refuses it as an unsigned frame and loses nothing: its sender judges the feed by pace and write staleness, as before.
It is a frame, not a link record: `LinkFraming.read` throws on an unknown record type, which would drop a peer's
link. A field was added to `blobhas` with it: `BlobHasItem.eta`, defaulted and ignored by an older reader. Nothing in
the fast codecs. `vectors/wire-v1.json` gained `blobProgressContent` and `blobHasContentSendingEta`, and nothing moved.
*Metadata cost:* the sender learns how fast its own file arrives at the neighbour it is feeding.

**Precedent — an asker withdraws its ask (`blobcancel`, under `CAP_BLOB_HAVE`, ADR 2026-10.nsr7).** A fourth type
under the same unshipped bit. The holder drops a parked ask, and takes a copy queued to the asker off the link before it
starts; nothing on the link changes, since a queued file is the holder's own business. A copy already streaming goes on:
cutting one short would need a link record, which tears down an older peer's link. A build without the type refuses it
as an unsigned frame, and the copy comes as before. `vectors/wire-v1.json` gained `blobCancelContent`.
*Metadata cost:* none beyond the ask it withdraws.

**Precedent — an ask for the bytes over Wi-Fi Aware only (`BlobReqContent.fastOnly`, ADR 2026-10.js2p).** A
recipient that has not approved a download its sender declared over the user's limit asks with `fastOnly = true`, and
a holder that reads it serves over a live Wi-Fi Aware link or one it raises, else not at all — never over Bluetooth.
The ask is CBOR, so rule 1 holds as for `offset`: the null is omitted, a plain ask is the bytes it always was
(`blobReqContent` did not move), and every older reader — Android builds and the iOS port's `CBORFields` — skips the
key and serves as before. No capability bit: the flag only narrows what a holder may do, and the asker sends a
fast-only ask only to a neighbour its own Wi-Fi Aware plane links or reaches, which an iPhone never is. The gap an
older Android holder leaves is its composite's fallback: one the asker reaches over Wi-Fi Aware, that cannot raise the
link inside the grace, sends over Bluetooth as it always has. The field is the asker's alone: nothing in `FileHeaderWire`
moved, and the holder's `FileMeta.fastOnly` never leaves the phone. Nothing in the fast codecs (`FrameTranscoder`
passes the unknown key through and verifies its own rebuild). No version bump, no discovery marker, no DB change on the
wire's account; `vectors/wire-v1.json` gained `blobReqContentFastOnly`, and nothing moved. *Metadata cost:* a
neighbour asked learns that this phone holds back a large download over Bluetooth — a setting, never which message.

**Precedent — a pull-through's hop budget and deadline (`BlobReqContent.pull`, `BlobReqContent.until`, ADR
2026-10.2drc, #195).** Every `blobreq` says how many phones deep it may still pull the blob through, the receiver
counted, and the root's deadline for pulling at all. The ask is CBOR, so rule 1 holds as for `offset` and `fastOnly`:
both nulls are omitted, a plain ask is the bytes it always was (`blobReqContent` did not move), and every older reader
skips the keys and serves as before. Rule 2 shaped the default: an absent `pull` reads as 1, a fetch only. That is the
conservative reading of every ask an older build or the iOS port sends today, never a repurpose of their silence. No
capability bit: the fields only narrow what a receiver does with an ask it cannot serve, and a holder serves whatever
it is told. The fast codecs were not touched: `FrameTranscoder` passes the two unknown keys through as text and verifies
its own rebuild (`FrameTranscoderTest`), and `FastFrameCodec` carries `signed` verbatim. No version bump, no discovery
marker; the database only projects two existing columns for the deadline. `vectors/wire-v1.json` gained
`blobReqContentPull` and `blobReqContentPullSpent`, and nothing moved. The iOS companion owes the fields, the rules and
the two vectors. *Metadata cost:* the budget tells a neighbour how far the asker is from the want's root, at most
`PULL_BUDGET` (3) rings, and the deadline is a DM's `sentAt` plus a day, which every carrier of the frame already reads.

**Precedent — a short video's description and a room post's size (`VideoInfo`, `ChatContent.attachmentSize`, ADR
2026-10.hmfe).** A video's bubble needs its duration, size and a poster before the bytes arrive, and none of the three
is a function of bytes the receiver holds yet, so derive-don't-carry cannot reach them until the blob lands (when the
receiver does re-derive the duration and size). They ride as one nested type with every field required — rule 6, and
rule 1's exception for a `ByteArray` — as `MessageContent.video` (named layout, the poster a CBOR byte string) and
`MessageContentV2` label 16 (raw), sealed, and as `ChatContent.video` in a room post. The room also gained
`ChatContent.attachmentSize`, declared by `BluetoothFetchGate.declaresSize`, the second field ADR 2026-10.js2p named:
a room post had no size for "Ask before large Bluetooth downloads" to judge. Both are null and omitted by default, so
every existing frame is the bytes it was; an older reader skips the keys (a room video draws there as a broken
picture, fetched ungated), and the fast codec passes the unknown keys through. A sealed frame's cleartext shell never
supplies either: `InboundPipeline.plaintextContent` clears them. No capability bit, no version bump;
`vectors/wire-v1.json` gained `messageContentVideo`, `messageContentV2Video` and `chatContentVideo`, and nothing
moved. *Metadata cost:* in the room, the poster and length are as public as the post. Sealed, the content stays private,
but not the fact that a poster rides along: the seal does not pad, so a video DM is about 6.5 KB longer than another
attachment DM, and its length shows a carrier it is a video.

**Precedent — a body's formatting as style ranges (`ChatContent.styles` / `MessageContent.styles` under `"s"`,
`MessageContentV2` label 17, ADR 2026-10.p95v).** Bold, italic, strikethrough and monospace are ranges beside a plain
body, never markup in it, so every surface built from the body (and every older reader) sees the same text. They ride as
one CBOR byte string whose bytes are the same in all three layouts: per span, `uvarint(startDelta)
uvarint((length << 3) | code)` (`StyleSpans`), so a typical span is 2 bytes and one bold word costs a v3 message 4 and a
room post 5. The field defaults to empty and `encodeDefaults = false` leaves it out, so an unformatted message is the
bytes it was in every layout — pinned by hand-written hex in `MessageContentTest` / `MessageContentV2Test` and by no
vector moving. **The value's type is frozen as a byte string, forever:** every extension rides inside the bytes (a new
style code, the code-7 escape), never as a new type at the key. A malformed byte string never throws (a truncated or
over-long uvarint ends the read), but a value of another CBOR type fails the typed decode, as with `video`: a sealed
message is dropped `DECRYPT_FAILED` and a room post is not carried by new builds — only a buggy sender's own message
is lost. A receiver normalises the spans once against the clamped body (`InboundPipeline.deliverChat`) and never takes
them off a sealed frame's cleartext shell (`plaintextContent`). An older reader skips the key and shows the text
plainly, so there is no capability bit; the reserved spoiler code (4), whose plain fallback is not harmless, will need
one. `FrameTranscoder` passes `"s"` through as an unknown text key (schema 1 never learns it), and `FastFrameCodec`
carries `signed` verbatim. No version bump; `vectors/wire-v1.json` gained `messageContentStyles`,
`messageContentV2Styles` and `chatContentStyles`, and nothing moved. *Metadata cost:* in the room the styles are as
public as the post; sealed, the seal does not pad, so a styled message is a few bytes longer than the same words plain.

**Precedent — declared languages (`ChatContent.lang` / `reads` and `MessageContent.lang` / `reads` under `"l"` /
`"r"`, `MessageContentV2` labels 18 / 19, ADR 2026-10.t2h6's 2026-10-29 amendment).** A sender says what language a
message was typed in (its keyboard's, or a composer translation's target) and what language they read: each a CBOR uint indexing `LanguageRegistry`, an append-only list of every
language in Mozilla's translation registry with the likeliest first, so the common ones cost one byte. Rule 1: both are
nullable and absent unless set, and the absence rules make the common case free — `"l"` absent means English or
unknown, `"r"` absent means the same as `"l"` (English when `"l"` is absent) or unknown — so a message in English by an
English reader is the bytes it was in every layout. The sender normalises (`DeclaredLangs.of`, and `sealedContent`
again off the row), and that is pinned by hand-written hex in `MessageContentTest` and by no vector moving. **The value's
type is frozen as a uint, forever, and the table is wire law:** an index never moves or changes its language (a retired
one is burned, rule 3); `vectors/wire-v1.json` carries the whole list as `languageRegistry` and `GoldenVectorTest`
fails unless it is a prefix of `LanguageRegistry.CODES`. A value of another type, or one past an `Int`, fails the typed
decode, as a wrong-typed `"s"` does: a sealed message is dropped `DECRYPT_FAILED` before anything commits (never a
`RATCHET_*` reason) and a room post is not carried by new builds — only a buggy sender's own message is lost. An index
this phone does not know, or a negative integer (an int, not a uint: a port must accept and ignore it rather than fail
the content), decodes and reads as nothing (`DeclaredLangs.fromWire`). In the room and a commons post they
ride the cleartext `ChatContent`; in a DM or group they ride sealed only, mapped by `sealedContent` and read by
`InboundPipeline.plaintextContent` off the plaintext — a sealed frame's shell never supplies them. A receiver treats
them as the sender's claim: a label for translation and the composer's hint, never a moderation, trust, routing or
crypto input. Older builds and the iOS port skip the keys and labels, so there is no capability bit, no `EncEnvelope.v`
or `MessageContent.v` bump, and no paired change. `vectors/wire-v1.json` gained `messageContentLang`,
`messageContentV2Lang`, `chatContentLang` and `languageRegistry`, and nothing moved. *Metadata cost:* 2 B for one field
under a v3 label, 3 B under a named key, 4–6 B for both (each value one byte below index 24, two from there);
`MeshManager.inlineAcksFor` counts them against the LoRa budget at the named size. In the room `reads` is as public as
the body, and it partly gives away a translated draft (an English post by a Spanish reader); sealed, only the members
see it, but the seal does not pad, so a declaring message is a few bytes longer than the same words undeclared.

**Precedent — translation models beside a file offer (`TransferPayload.md`, ADR 2026-11.ejn8).** A direct transfer
can carry translation models. Its OFFER stays a whole file offer, `knit-translation-models.tar` with its size and
`application/x-tar`, and gains `md`: a CBOR array of uints, each a direction's pin (the first four bytes of its
weights' SHA-256, an unsigned 32-bit number). On the ACCEPT, `md` is the subset the receiver takes. Rule 1: nullable
and absent from every plain file transfer, whose OFFER is still the golden vector `messageContentTransferOffer`, byte
for byte. Rule 6 does not apply, since `md` is a list of scalars, not a nested type.

There is **no capability bit**. A build that ignores the key (an older one, one without translation, the iOS port)
takes the offer as the archive file it also is, and its ACCEPT, naming no pins, is sent the whole archive. A receiver
treats the pins as a claim only:

- It refuses the list unless it holds 1–64 entries, each in `0..0xFFFFFFFF` and none repeated.
- It reads each pin through its own table, and installs nothing its pins do not match.
- A sender reads an ACCEPT's pins only through its own offer's list.

*Metadata cost:* 14 B for two pins (key 3, array header 1, five a pin), pinned in `MessageContentTest`, and 0 B on
every other frame. No vector moved, and no paired change was needed.

**Precedent — the reserved ctl spent (`CTL_SCOPE_CONFIG = 7`, `MessageContent.sc`, docs/SPOOL_PROTOCOL.md §5,
ADR 2026-10.8kfx).** The value the `CTL_PROFILE` precedent above held back is now on the wire: `sc:
ScopeConfigPayload?` beside `ctl = 7`, naming a conversation's relays and bounds, sealed in the DM form or the group
sender-key form and applied last-writer-wins on `(version, issuer)`. Rule 1: nullable, absent from every frame that
does not set it, so no existing golden vector moved. Rule 6 shaped the payload: every field but `groupId` is required,
so a config never encodes as `{}` and no port fills in a spool list or a bound it was not sent. The compact v3 layout
has no label for it, so `MessageContentV2.hasNamedOnlyPayload` sends it in the named form, as it does `gk`, `xf` and
`cl`; without that, the compact encoder would drop `sc` and ship `ctl = 7` with nothing beside it. No `EncEnvelope.v`
bump, no `MessageContent.MAX_SUPPORTED` bump and no capability bit (C-5-6): an older build, and the iOS port, which
has no spool plane, consume the unknown ctl as the chain-advancing silent no-op. The receiver's refusals (a URL it
cannot dial, a config naming another conversation, a departed member's) are delivery gates,
never carry gates (rule 5). `vectors/wire-v1.json` gained `messageContentScopeConfigDm` and
`messageContentScopeConfigGroup`, and nothing moved. *Metadata cost:* none on the wire — a sealed ctl is
indistinguishable from any other sealed chat frame — beyond its length, and the relays it names are visible only to
the conversation's members.

**Precedent — the nested-type rule (rule 6) came from the interop audit, not a split.** The 2026-10 audit
decoded `{"inner": {}}` both ways: kotlinx-cbor gave a null `inner`, iOS an `inner` of defaults. No nested
wire type was all-defaults then, so no frame read differently on the two platforms. The rule keeps it that
way, so "absent" and "present with nothing set" never read differently across the two platforms.
`IosPayloadShapesTest.an empty nested map decodes as null for a nullable field` pins
kotlinx's half.

**Precedent — a field rather than a ctl, because the doors already admit the frame (read receipts, ADR
2026-11.z6jw).** `MessageContent.rm: Long?` (named `"rm"`, compact label 20) is a read bitmask over a
`CTL_RECEIPT`'s acked ids as sent (`ack` then `acks`), or over a plain DM's inline `acks`. Rule 1: nullable and absent
toward any author without `Protocol.CAP_READ_RECEIPTS = 0x200000`, so those frames are byte-identical to before
(pinned). `messageContentReadReceipt`, `messageContentV2ReadReceipt` and `messageContentV2InlineAcksRead` were added
and no vector moved. Why not a new `CTL_READ`: every shipped build refuses an unknown ctl at the LoRa compact door
(`admitsLoraDirect`) and the unsigned live-link door (`unsignedButNotATick`), so a new ctl could never share a packet
with the ✓✓ it must ride on LoRa. An old receiver skips the label and applies the ids as a plain ✓✓, which is true,
since a read implies a delivery. The cap bit exists only so nothing read-related is spent on an author who cannot use
it. Toward a capable author `rm` is always present, at a width set by the list's length alone: a mask spelled at its
shortest grows a byte for some read patterns, so the first cut leaked which ids were read through the length of a
compact ✓✓ until review caught it. Bits past the list are ignored, so from 5 to 62 ids the sender sets the first bit
past the list, and at 64 ids Kotlin's shift wraps (`-1L shl 64 == -1L`); `ReadMaskTest` pins one length per n.

**Precedent — a field rather than a ctl, and a property of the frame rather than the profile (one-sided adds, ADR
2026-11.sc3w).** `ProfilePayload.contactRequest: Boolean?` (named `"contactRequest"`, compact `ProfileV2` label 11) marks
the intro a sender sent because its user added the recipient: emitted only as `true`, on every copy of that pending intro,
re-sends included, and absent on an answer, the sealed fan-out and a commons intro. Rule 1: absent everywhere else, so
every other profile's bytes are unchanged; `vectors/wire-v1.json` gained `messageContentProfileContactRequest` and
`messageContentV2ProfileContactRequest` and no vector moved. Sealed-only, like the badges and `meshcoreKey`: never on
`ProfileContent`, never named by the cleartext writer, so a carrier never learns who asked whom. Unlike them it is never
stored: the receiver reads it once, after the commit, and records a request in a store of its own (never the peer row,
never a message). Why not a new ctl: the intro already is a `CTL_PROFILE` every build opens, and its X3DH init is what
the request is keyed by; a new ctl would be a second frame whose only job is to name the first. An older receiver skips the
key or label and opens the intro as before. An older sender's intro is unmarked, so a new receiver raises no request for
it and holds its answer until its user adds the sender some other way — the accepted cost the ADR records. *Metadata
cost:* two bytes on the compact layout (sixteen named) on the marked intro alone; the intro is already told apart by
the X3DH init its header carries, so the two bytes tell a carrier only that the intro was a user's add rather than a commons
member's, which it is accepted to learn.

**Precedent — a picture's ThumbHash (`ChatContent.thumb` / `MessageContent.thumb` under `"th"`, `MessageContentV2`
label 21, ADR 2026-11.sv25).** A photo, GIF or sticker message carries the picture's ThumbHash (at most 25 B: a blurred
placeholder, an approximate aspect ratio and an alpha flag) so a receiver draws something of the picture's shape before
its bytes land. It rides as one CBOR byte string of the hash's own bytes in all three layouts — sealed in a DM or group
(`MessageContent`, `MessageContentV2`), cleartext and signed in a room or commons post (`ChatContent`). Rule 1: nullable
and absent unless set, so a message without one is the bytes it was in every layout, pinned by hand-written hex in
`MessageContentTest` and by no vector moving. It is a bare byte string, not a nested map and not a defaulted
`ByteArray` (the `Thumb` wrapper keeps content equality, as `styles`' serializer does), so rules 1 and 6 hold as written.
**The value's type is frozen as a byte string, forever:** a value of another CBOR type fails the typed decode, as a
wrong-typed `"s"` does (a sealed message is dropped `DECRYPT_FAILED`, a room post is not carried by new builds). Any
length decodes: the serializer wraps whatever byte string came, and only `MessageContent.normalized` (both content
decoders) and room delivery drop a thumb, alone, unless `ThumbHash.isWellFormed` keeps it (the header's exact length,
25 B at most) beside an `image/*` attachment — so a malformed cosmetic field never costs the message around it. A
video keeps its poster (ADR 2026-10.hmfe); a file, a voice note or a link card carries none. A receiver never reads
one off a sealed frame's cleartext shell (`InboundPipeline.plaintextContent`). The compact LoRa copy sheds the thumb
first when the copy is over its board's budget, alone when that is enough (`compactCopyOf`), and the signed copy
back-fills it. An older reader skips the key and the label and draws the arriving card it always did, so there is no
capability bit, no `EncEnvelope.v` or `MessageContent.v` bump; `FrameTranscoder` passes `"th"` through as an unknown
text key and `FastFrameCodec` carries `signed` verbatim. `vectors/wire-v1.json` gained `messageContentThumb`,
`messageContentV2Thumb` and `chatContentThumb`, and nothing moved. *Metadata cost:* 28 B in the compact layout and
30 B under a named key for the largest hash; in the room the placeholder is as public as the post. Sealed, the content
stays private, but the seal does not pad, so a picture DM is about 30 B longer than another attachment DM and its
length tells a carrier "picture". The iOS port reading `th`, then emitting it, is owed.

**Precedent — a later copy's written time (`MessageContent.ot` under `"ot"`, `MessageContentV2` label 24; the knit-pair
contract `session-set` §6, revisions 68, 69 and 80, paired with knit-ios).** Every re-seal between peers in the session set,
and a first send that goes out more than `Protocol.MAX_FUTURE_SKEW_MS` from when it was written (one that waited for keys),
carries the sealer's clock as its frame `sentAt`, in the AAD and the envelope, and the written time inside the seal
as a CBOR unsigned integer in ms. Rule 1: nullable and absent unless set, and the last field of both layouts (`"ot"` after
`"al"`, label 24 after 23; labels 22 and 23 are message edits' `ed` and albums' `al`), so every other frame is the bytes it was,
pinned by hand-written hex in `MessageContentTest` / `MessageContentV2Test`; `vectors/wire-v1.json` gained
`messageContentResent` and `messageContentV2Resent` and nothing moved. **The value's type is frozen as an integer:** a text
`"ot"` fails the typed decode (`DECRYPT_FAILED`), and a negative one reads as absent. A receiver reads it only for a DM to
itself in its one-to-one thread with the sender, clamped to at most the frame's `sentAt` plus the skew, and files and
notifies by it; carriers, custody, the spool and the ratchet read the frame's stamp. An older reader skips the key and the
label and files the copy at the frame's stamp, the re-send time: no capability bit, no `EncEnvelope.v` or
`MessageContent.v` bump. A classical pair's copy and a group message never carry it. *Metadata cost:* 12 B under the named
key and 11 B in the compact layout for a stamp past 2^32 ms (label 24 takes two bytes, `0x18 0x18`), on a late copy alone; it is sealed, so a carrier learns nothing
beyond what the fresh `sentAt` on a known id already told it, that this is a later copy.

**Precedent — post-quantum key agreement, five additive moves at once (`CAP_PQ`, `pqkeys`, `EncEnvelope.v = 4`, three
nullable fields and `CTL_PQ_ROOT`; ADR 2026-11.d97g's Phase 1a and 1e, paired with knit-ios, December 2026).** Each
move takes a route an earlier precedent opened, and nothing is parked beyond `docs/NEXT_WIRE_BREAK.md` item 17, which
makes it mandatory at the break. (1) **The bit.** `CAP_PQ = 0x1000000` (bit 24, the next free one) rides the signed
profile only, through `MeshManager.capabilitiesWith` and never `LOCAL_CAPABILITIES`, so no HELLO, advert or Wi-Fi Aware
SSI carries it (`ProtocolTest`): the `CAP_DOORBELL` precedent from the other side. It is a hint to fetch, never the
gate: a sender seals v4 on the prekey it holds. A pinned profile's `CAP_PQ` is sticky, and a peer whose post-quantum
key is pinned keeps its ratchet bits too, whatever a newer profile says. (2) **The type.** `pqkeys` is a new `type`
string with its own content class, added **non-custodial** by the `commons` route: `FrameType.isCustodial` is
untouched, so no fielded build holds a row another would not, and `custody-v1.json` does not move. Unlike `commons` it
rides the radios: flooded once per publish under a canonical `FrameId` (every build since v2.10.0 drops another shape,
rule 7) and fetched on demand. A shipped build decodes it, relays it while it has TTL, verifies it when its sender is
pinned, and keeps and serves nothing. At about 9 kB it never fits a fast path, LoRa's allow-list refuses it, and the
door caps its `signed` at 10,240 bytes before decode. (3) **The version.** `EncEnvelope.v = 4` follows v3's lessons:
`nonce` and `keys` ride empty, never left out, so every older decoder shape still decodes, and therefore carries, a v4
envelope and drops it locally (`UNKNOWN_ENVELOPE_VERSION`;
`InboundPipelineTest.anEnvelopeOfAnUnknownVersionIsDroppedLocallyAndStillCarried` asserts both halves, where the older
case asserted only the drop). Every reader of `v` moved together: `EncEnvelope.isDmRatchetVersion` admits 4, so
`ScopeFrames.eligibleForDm` carries a v4 DM on the spool. v4 is a DM form by rule, as v3 is: a v4 without the DM
header, or a v2 or v3 init carrying `pq`, is `RATCHET_BAD_HEADER`. ADR 059 had earmarked the number for a compact group
form, which now takes the next free one. Once a session confirms its frames are v2 and v3 byte for byte, so the steady
state costs nothing. (4) **The fields.** `RatchetInit.pq`, `ProfileContent.pqv` and `KeyReqContent.pq`, each nullable,
declared after every existing field and elided when absent (rule 1), so no fixture moved (`WireSerializationTest`: a
frame without them is byte for byte what it was). `PqInit` and `PqWant` are nested types whose fields are all required
(rule 6). An older reader ignores all three, and a shipped build answers a `keyreq`'s `nodeIds` as before. (5) **The
ctl.** `CTL_PQ_ROOT = 14`, the next free value, is sent only inside a v4 session, which no older build opens. *Metadata
cost:* a `pqkeys` frame names its sender in the clear, as a profile does, about 9 kB a week per phone. A session's
first frames grow by about 1.6 kB until it confirms, which tells a carrier that a new or re-rooted post-quantum session
exists between a pair it already sees; nothing after that.

**Precedent — an edit is a numbered reply (`MessageContent.ed` under `"ed"`, `MessageContentV2` label 22, ADR
2026-12.awwd).** An edit of a DM or group message is an ordinary sealed `chat` frame with `ctl = null`, the new words in
the existing conversational fields, a `replyTo` naming the original with an empty author and snippet, and one new
nullable field, `ed`: the author's edit number for that message, a CBOR uint counted from 1, read as a 64-bit value and
range-checked whole (kotlinx CBOR would narrow a uint past `Int.MAX_VALUE` silently, so `2^32 + 3` would read as edit 3 on
Android and as itself on another port; a port must refuse it). Not a new ctl: a ctl is a
silent no-op on every older build, so they would never see the correction, and the LoRa compact door refuses an unknown
ctl. Not a capability bit: the reply shape is the fallback, so an older Android build, knit-ios before its mirror, and a
pre-ratchet v1 peer skip the key or label and store an ordinary reply whose quote their verifier rebuilds from the
original they hold — the correction lands quoting what it corrects. Not the target id in `ed` itself (18 B and no
`replyTo`): an older build would show that as an unexplained duplicate. Rule 1: nullable and absent unless set, so a
message that is not an edit is the bytes it was in both sealed layouts, pinned by hand-written hex in
`MessageContentV2Test`. `MessageEntity.sealedContent` never sets it (`MessageContentTest`'s mapping guard lists it as
machinery), so an edited row re-sent under its own id is an ordinary message carrying its current words; only the edit
send and its re-send build an `ed` frame. A receiver reads it off the decrypted plaintext of a frame whose `ctl` is null,
never the cleartext shell. Custody and the spool need nothing: a sealed `chat` is already custodial and scope-eligible.
`vectors/wire-v1.json` gained `messageContentV2Edit` and `messageContentEditNamed`, and nothing moved. *Byte cost:*

| Form | Bytes over a plain message with the same words |
|---|---|
| `ed` (label 22 + a uint ≤ 23), compact | 2 B |
| `ed` (key `"ed"` + a uint ≤ 23), named | 4 B |
| `replyTo` with an empty author and snippet, compact (`ReplyRefV2`: 16 B id, 16 B node id, two empty strings, labels) | 42 B |
| Any message that is not an edit | 0 B |

*Metadata cost:* none beyond a reply's: the seal hides that the reply is an edit. The iOS port reading `ed`, then
emitting it, is owed (paired).

**Precedent — an album is a tag on each picture (`MessageContent.al` / `ChatContent.al` under `"al"`, `MessageContentV2`
label 23, ADR 2026-12.tpnz).** Several photos picked at once go as one ordinary message per picture, each carrying the same
five-byte tag: a 4-byte album id (random per album, big-endian), then one byte with the picture's index in its high nibble
and `count - 1` in its low one. A receiver folds a sender's rows sharing an id into one grid; the caption, reply and
mentions ride on the last picture. Not one message holding several attachments: custody, the blob exchange, screening,
Cover faces, ThumbHash, LoRa references and receipts are all per message and per blob, and an older build — and knit-ios
before its mirror — would show the first picture and lose the rest; with a tag per picture it shows every picture as its
own bubble. Not a capability bit, for the same reason. Not a client-side guess from timing alone: the mesh delivers out of
order and two separate sends seconds apart would merge. Rule 1: nullable and absent unless set, so a picture sent alone,
and every other message, is the bytes it was in both sealed layouts and in a room post, pinned by hand-written hex in
`MessageContentTest`. A byte string forever: any length decodes, and `MessageContent.normalized` (and room delivery,
through `admittedAlbum`) keeps it only when it is exactly five bytes naming an index inside a count of 2–16 beside an image
attachment; anything else is dropped alone, never the message. A wrong CBOR type fails the content's decode as `"th"`
does. A sealed message's tag is read off its plaintext only, never the shell. It is a drawing hint, never a trust,
routing, custody or download input, and a receiver compares ids only within one sender's rows, so a forged tag can only
rearrange its own sender's pictures. `MessageEntity.sealedContent` maps it from the row's `albumId` / `albumIndex` /
`albumCount` (DB v45), so every re-seal keeps it, and the LoRa compact copy keeps it too (seven bytes, never shed), so a
compact copy that lands first stores the same place. `vectors/wire-v1.json` gained `messageContentAlbum`,
`messageContentV2Album` and `chatContentAlbum`, and nothing moved. *Byte cost:*

| Form | Bytes over the same picture sent alone |
|---|---|
| `al` (label 23 + a 5-byte string), compact | 7 B |
| `al` (key `"al"` + a 5-byte string), named or room | 9 B |
| A picture sent alone, or any other message | 0 B |

*Metadata cost:* in the room, a listener learns which posts one person sent together, which their timing already told.
Sealed, nothing: the tag is inside the seal. The id is drawn fresh per album from `SecureRandom`, so it links nothing across
albums. The iOS port reading `al` and drawing the grid, then emitting it, is owed (paired).

**Precedent — the session set retires a ctl and moves one sender rule inside v4 (ADR 2026-12.p57z; the knit-pair
contract `session-set`, paired with knit-ios).** v4 is unfielded (post-quantum is off in every release build), so its
rules could still change. (1) **`CTL_PQ_ROOT` (14) is retired:** a phone never sends it, and on receipt it stays a
no-op; the value is never reused. (2) **The flag rule:** every frame of a session that declares a loss (a v4 init with
`FLAG_RESET` and `CTL_SESSION_RESET`) carries `FLAG_RESET` while its init rides, not only the first, so a follow-up
that arrives first doesn't add the session as a plain init. No new capability bit: post-quantum is the gate. Classical
frames don't change.

**When you bump a version layer:** add a round-trip test plus an "unknown higher version drops locally
but is counted" test. New crypto scheme ⇒ bump `EncEnvelope.MAX_SUPPORTED_VERSION` + every branch that
tests the version (`InboundPipeline.decryptAndDeliver`, `MeshManager`'s inline-ack give-back,
`ScopeFrames`) **together** — bumping MAX without the branches converts the clean unknown-version drop
into `DECRYPT_FAILED` noise, and a missed equality branch silently routes the new version to an older
path. New content schema ⇒ bump `MessageContent.MAX_SUPPORTED` (or, for the compact schema,
`MessageContentV2.MAX_SUPPORTED`).
