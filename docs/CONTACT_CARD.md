# The contact card

**A device's identity as a signed, shareable link — the QR code at a distance.**

|                    |                                                                                              |
|--------------------|----------------------------------------------------------------------------------------------|
| Layout version     | 1                                                                                            |
| Status             | Shipped 2026-08-25 (ADR 042); one-sided adds 2026-11 (ADR 2026-11.sc3w)                       |
| Reference          | `mesh/crypto/ContactCard.kt` (codec), `contacts/ContactCards` (minter), `contacts/ContactImporter` (import rules), `mesh/IntroSync` (the handshake driver) |
| Executable anchors | `ContactCardTest` (golden vectors below), `ContactImporterTest`, `ContactCardsTest`, `IntroSyncTest`, `ScopeVectorTest` (the pair scope) |

## 1. What it is for

Two people who can only pass each other a short string — an SMS, an e-mail, a call, another messenger —
pin each other's key and become contacts without a chat message and without a camera. Each shares their
card; each imports the other's. Import pins the key, makes the peer a contact, and starts the **intro**:
a sealed `CTL_PROFILE` DM whose X3DH init rides every copy until the peer answers. Scanning someone's code
starts the same intro (ADR 2026-11.sc3w). The peers' ratchet sessions confirm — the responder's on
receipt, the initiator's on the answer — and from that moment the ordinary spool DM scope exists on both
sides (`docs/SPOOL_PROTOCOL.md` §3.1). Until then, when both run the Internet plane, the pair meets at a
**pair scope** derived from the two identities (§3.5 there). Over the radios the same intro rides as any DM
would; it never rides LoRa (an intro is never offered to the compact door). The driver only decides *when*
to send.

**One side adds, the other is asked (ADR 2026-11.sc3w).** An intro sent because its user added the peer —
a link imported or a code scanned, and every re-send of it — is marked `ProfilePayload.contactRequest`. The
peer answers an init only once the sender's DM counts as accepted there (accepted, verified or written to)
and the sender isn't blocked. A marked intro from a sender it hasn't accepted raises "added you" in Message
Requests (Add / Block / Dismiss), and Add sends the answer at once. Nothing the peer's phone sends by itself answers
in its place: its tick for the adder's Nearby or group post goes in the clear, and its group seed acks, key requests
and seed DMs to the adder wait (ADR 2026-12.ajfq). So within radio reach — directly or
through other phones and custody — a one-sided add reaches the other person as a request, and the adder's
line stays at "waiting for them to add you back" until they do. At a distance the peer is not subscribed to
the pair scope until it imports the adder's card, which is why the adder is told to send their link too: the
token invite that would close that gap is still deferred (§7).

Precedent: Briar's "add contact at a distance" (exchange `briar://` links, then rendezvous).

## 2. Layout

```
Signed { body: bstr, sig: bstr }              // the house CBOR: definite-length, unknown keys ignored,
Body   { v: 1, id: str, pk: bstr(64),        //   defaults omitted; bstr = CBOR byte string
         name?: str, sp?: [str], iat: int }
sig    = Ed25519(IK_sign, "knit/card/v1" ‖ body)
```

- `id` — the 26-char base32 node id; `pk` — the raw `sigPub ‖ hpkePub` (the `PublicKeyBundle` proto's two
  keys, in that order). Self-certifying: `NodeId.fromPublicKeyBundle(bundle(pk)) == id`.
- `name` — the owner's display name, single-line, ≤ 32 chars; a stored profile name always outranks it
  on import. `sp` — up to 3 relay URLs the owner uses, never with a `?k=` bearer token; the reference client puts its
  home relay first (ADR 2026-10.8kfx), and an importer that keeps a public relay leaves public ones out of the relays it
  offers to add. `iat` — issue time, epoch millis.
- The `body` bytes are opaque end to end: a parser verifies `sig` over exactly the bytes it received and
  never re-encodes them (the `WireEnvelope.signed`/`sig` discipline), so a field added to `Body` is
  additive under `ignoreUnknownKeys`. `v` exists for the change that rule cannot absorb.

Text forms, all accepted by `ContactCard.parse`: `https://getknit.app/c#<base64url(Signed)>` (the card
rides the fragment, which a browser never sends to the server), `knit://c/<…>`, the bare base64url
string, and the legacy QR code `knit-id:v1:<nodeId>:<bundle>` (no name, no relays, self-certification
only). A link is found anywhere in pasted text. A minimal card is ~180 bytes (~240-char link); one with a
name and a relay ~230 bytes.

## 3. Trust

A card is authentic (the signature and the self-certifying id make a forged or edited card impossible
without the key) but the channel it arrived over is not: an SMS can be spoofed and the name is chosen by
whoever sent the card. So an import **pins + accepts but never verifies**; the safety number is shown
at import and on the profile for the pair to compare over a call, and the preview also shows the alias
derived from the key (ADR 058) — and the `Name (Alias)` form if the card's name is one this device already
knows another identity by, a stranger gone quiet for a week included (ADR 2026-10.k8ge), so the preview can carry
an alias that the imported contact, now never stale, then drops. A differing key for a node id already
pinned is refused, never swapped in. Relay hints are displayed, never applied *silently* — adding a relay
hands it every scope id and IP this device has, so a hint's inline **Add** goes through the relay invite
sheet (`docs/RELAY_INVITE.md`, ADR 2026-09.tmbq): the host named, the cost stated, the disclosure folded in
the first time, nothing stored before the tap.

## 4. The intro driver (`IntroSync`)

- **Send when sealable, re-send on a floor.** The intro goes out the moment the peer's pinned profile
  carries `CAP_RATCHET` and a prekey — from a radio flood, a LoRa beacon, `KeyExchange`, or a pull from
  the pair scope — and again every 20 h while the session stays unconfirmed (under the 24 h custody TTL,
  so a live copy always exists). A re-send carries the same init; the peer's engine treats it as resolved.
- **Answer an unconfirmed peer — once we have added them.** A v2 frame whose header still carries the X3DH
  init proves its sender has seen nothing of ours; one sealed frame back (at most hourly per init) confirms
  them. It goes only when the sender isn't blocked and its DM is accepted here, or it shares a group we accept, or we
  have sealed to it before (ADR 2026-11.sc3w); otherwise the init is owed, and answered the moment the user adds them back by any path (Add on the
  request, accepting a message request, importing their link, scanning their code, verifying, writing to
  them), after a restart too: on the held responder session when one stands, through an intro of our own when
  a restore left none. An init that opens before the sender's profile has pinned its prekey (a spool listing
  is unordered, so a pulled intro can overtake it) is owed the same way, and answered when that profile pins.
  A stranger's ordinary DM still confirms its sender's session through our sealed ✓✓, which is never held.
  Nothing else we send by ourselves does while that session is quiet (ours as responder, never sealed on, the sender
  not accepted): a tick for their Nearby or group post goes as the cleartext receipt, and our seed acks, key requests
  and seed DMs to them wait until we add them or accept a group they are in (ADR 2026-12.ajfq).
- **Mark what the user asked for.** Every copy of an intro registered because the user added the peer
  carries `contactRequest = true`; an answer, the sealed fan-out and a commons member's intro never do.
- **Grace.** After our own session confirms, the pair scope stays subscribed and pushed into for 48 h so
  the peer — who holds no DM scope yet — can still pull the answer; then it is dropped.
- State is three sets in the settings store (`pending_intros`, `intro_grace`, `"<peerId>|<millis>"`, and
  `pending_intro_requests`, the pending peers the user added); at most 8 intros pending at once, oldest
  evicted. A pending intro never expires: one the peer never accepts is re-sent every 20 h until 8 newer
  ones push it out (ADR 2026-11.sc3w's accepted cost). A blocked peer is never registered, and a block
  withdraws a pending intro.
- **The request store** (`ContactRequestStore`, the `contact_requests` key) keeps at most 32 standing requests,
  one per sender, keyed by the init that raised them, and at most 32 dismissed `(sender, init)` pairs. A re-send
  of the same intro changes nothing; a new init replaces a standing request's init silently, keeping its first-seen
  time, and raises one where none stood; past the cap a request whose init was replaced goes first; a dismissed init
  never raises one again. It clears on accept and block, and a requester's peer row is
  kept from the stranger sweep.

## 5. Golden vectors

Pinned by `ContactCardTest` (rows are add-never-move). Keys: Ed25519 from seed `fixture(32, 1)`, X25519
scalar `fixture(32, 2)`, where `fixture(n, seed)[i] = (7·i + seed) mod 256`.

```
nodeId      = 4cgq2pnhh6p3j3afwsue3chrpi
bundle      = omZzaWdQdWJYIOQDCZjP1a0XI8Fp+VaqC564YZtZkr1hLCr0KOvHn43wZ2hwa2VQdWJYIHPnmXHJEQApcjYyqAtwe/T2LBJXYzRuHocY1sDcw6o6
fullCard    = name "Ann", sp ["wss://lax.spool.getknit.app/spool/v1"], iat 1756100000000:
              omRib2R5WKimYXYBYmlkeBo0Y2dxMnBuaGg2cDNqM2Fmd3N1ZTNjaHJwaWJwa1hA5AMJmM_VrRcjwWn5VqoLnrhhm1mSvWEsKvQo68efjfBz55lxyREAKXI2MqgLcHv0
              9iwSV2M0bh6HGNbA3MOqOmRuYW1lY0FubmJzcIF4JHdzczovL2xheC5zcG9vbC5nZXRrbml0LmFwcC9zcG9vbC92MWNpYXQbAAABmN-3eQBjc2lnWECn4VUyYreX
              sIMy1qJZ0Lan7cjpXGgbCijTCfSD68vSkGUrLis_L5ybjYzE86B8AR6MbQdZ3f6f62UsQPQyRPoH
minimalCard = no name, no sp, iat 0:
              omRib2R5WGijYXYBYmlkeBo0Y2dxMnBuaGg2cDNqM2Fmd3N1ZTNjaHJwaWJwa1hA5AMJmM_VrRcjwWn5VqoLnrhhm1mSvWEsKvQo68efjfBz55lxyREAKXI2MqgLcHv0
              9iwSV2M0bh6HGNbA3MOqOmNzaWdYQLL2FdNZ6dxdvl8HfEBnbj8yNsSoGoCPELMEIXuO6kA04Ra6SeNRPkpg1UGmp1ZQgU3qjVOpM6JdH3puOvfihQA
```

## 6. Out of repo

`https://getknit.app/.well-known/assetlinks.json` must list `app.getknit.knit` with **both** signing
certificates (Play App Signing, and the distribution key F-Droid/GitHub/offline-share installs carry) for
the `https` link to open the app on Android 12+; until then an unverified link opens in the browser, so
the `/c` landing page must build the `knit://c/<fragment>` link client-side ("Open in Knit") beside the
install links, and must not redirect `/c` to `/c/`; the relay invite's `/r` (`docs/RELAY_INVITE.md` §6)
needs the same treatment. Lab devices (debug-signed) never verify — use
`adb shell pm set-app-links --package app.getknit.knit 2 getknit.app` or the `knit://` form.

## 7. Deferred

A one-sided invite at a distance (a token-derived, profile-only rendezvous; the contact-request inbox it needed
shipped with ADR 2026-11.sc3w), a prekey in the card (gated on `iat`, so an importer can seal the intro without waiting for the peer's profile), a
node-id-only import over the radios (`KeyExchange.want`), and session recovery over the pair scope for
existing contacts — all recorded in `.agents/memory/roadmap.md`.
