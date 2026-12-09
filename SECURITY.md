# Security Policy

Knit is an end-to-end-encrypted mesh messenger. Security reports are taken seriously, but note the
project ships **as-is with no warranty or guaranteed response** (see [`CONTRIBUTING.md`](CONTRIBUTING.md)).

## Reporting a vulnerability

**Please do not open a public issue or pull request for security vulnerabilities.** Public disclosure
before a fix exists puts users at risk.

Instead, report privately through GitHub's [**private vulnerability reporting**][report] — the
"Report a vulnerability" button on the repository's *Security* tab — which opens a private draft
advisory visible only to the maintainers. If you'd prefer email, write to **jeff@getknit.app**.
Please include:

- a description of the issue and its impact,
- steps to reproduce (or a proof of concept), and
- the affected version / commit.

Please allow reasonable time for a fix before any public disclosure. As a best-effort project,
there is no guaranteed acknowledgement or remediation timeline, but genuine reports will be reviewed.

[report]: https://github.com/getknit/knit/security/advisories/new

## Scope and known limitations

Knit is experimental. Several properties are **intentional design trade-offs, not vulnerabilities** —
they are documented and out of scope for reports:

- **The public "Nearby" broadcast room is plaintext by design** (it has no fixed recipient set), and
  its receipts and reactions stay cleartext with it.
- **Forward secrecy is epoch-granular, not per-message.** DMs run an epoch ratchet
  ([`docs/FORWARD_SECRECY_RATCHET.md`](docs/FORWARD_SECRECY_RATCHET.md)) and fully-updated groups a
  sender-key ratchet over those sessions
  ([`docs/GROUP_FORWARD_SECRECY.md`](docs/GROUP_FORWARD_SECRECY.md)), so a compromise exposes a
  bounded window rather than everything ever sent. The window is real, though: §9 of each doc lists
  the retention horizons that bound it.
- **Conversations with pre-ratchet builds fall back to the static-key scheme**, which has no forward
  secrecy, and one member on an old build pins a whole group to it. Receipts and reactions toward
  those peers fall back to their cleartext form for the same reason.
- **Post-quantum protection is built and not yet on in releases; it will cover private messages between two
  up-to-date phones, and nothing wider.** A future release turns it on. Release builds have it off until then, and
  debug builds built from source have it on for testing. Once it is on, when both phones run that release or later,
  and an iPhone among them runs iOS 26 or later, a DM session's keys come from X25519 and ML-KEM-1024 together, so
  ciphertext recorded from then on can't be read later with a quantum computer. Existing sessions between two such
  phones switch over on their own. Each phone also publishes an ML-DSA-87 identity key; once a peer has pinned it,
  that peer refuses to fall back to classical keys with it. Not covered: messages with a phone on an
  older version or an iPhone below iOS 26; messages sent before a peer's post-quantum keys first reach you (someone who
  blocks them keeps that pair classical) and a session's traffic before it switches over; groups an old member pins to
  the static-key scheme, and a group's keys until their next rotation; the compact copy of a private message sent over
  a LoRa board, which stays classical X25519; the encryption of the radio links themselves, of connections to
  Internet relays and of call audio (a private message crossing a link or a relay stays covered); and the backup
  recovery key, which now also guards the post-quantum identity key derived from the backed-up seed. Message
  signatures stay Ed25519, so a forger who has a quantum computer before the planned wire break could still
  impersonate a phone
  ([ADR 2026-11.d97g](.agents/memory/decisions/2026-11-d97g-post-quantum-key-agreement-ships-additively-and-the-wire-break-makes-it-mandator.md)).
- **DMs currently flood the whole mesh** (only the addressed recipient delivers/acks); targeted
  multi-hop routing is future work, so relays see who is talking to whom and how often.
- **Trust-on-first-use (TOFU)** key pinning: a relay substituting keys before first contact is
  mitigated by out-of-band safety-number / QR verification, not prevented.
- **A phone running the mesh can be recognised by its Wi-Fi Aware advert.** Since 2.13.0 its Bluetooth
  adverts no longer carry its node id. They carry a tag that changes every 15 minutes and each time the mesh
  starts, from a fresh Bluetooth address, and only the phone's direct contacts, who hold the presence key it
  sent them, can match a tag to it
  ([ADR 2026-11.xp6d](.agents/memory/decisions/2026-11-xp6d-a-bluetooth-advert-names-a-rotating-tag.md)). A
  Bluetooth scanner still sees that a Knit phone is there, but not which one. Its Wi-Fi Aware advert still
  carries the node id in the clear, and that id stays the same across places, days and restarts, so a Wi-Fi
  Aware scanner can log when the same phone passes. Anyone who has seen that id once in the mesh can put a
  name to it, because profiles carry the name beside the id unsealed. Blinding the Wi-Fi Aware advert waits
  for the next wire break ([`docs/NEXT_WIRE_BREAK.md`](docs/NEXT_WIRE_BREAK.md) item 13). Phones on 2.12.x or
  earlier still put the id in their Bluetooth adverts too. Blinding hides a phone from scanners, not from
  the mesh: a device that advertises itself as a Knit phone gets dialed by the phones in range and reads
  each one's node id in the link handshake. A phone's own messages, typing cues and receipts sent over
  Bluetooth's connectionless side channel name it as their author whenever another Knit phone is near.
- **What a listener reads off a link.** Between two phones on this build or later, a Bluetooth or Wi-Fi
  Aware link is sealed: after two random public keys, everything (the handshake with the node id, every
  frame and file) is AES-256-GCM ciphertext. Once the two phones hold each other's profile, a device
  relaying between them can't read the link or sit in its middle. At their first meeting, a relay can still
  pass each phone off to the other as an older build and link them unsealed, as it could before. A listener
  still sees the sizes and timing of what crosses, since nothing is
  padded. A link with a phone on an older build (v2.11.0 and earlier) is not sealed: its handshake and
  every frame's routing fields are readable as before (the Wi-Fi Aware data path's key is a constant every
  build ships). Outside links, the adverts, the Wi-Fi Aware discovery messages and the Bluetooth side
  channel stay readable.

- **A nearby phone can choose which carried message a full phone lets go.** When a phone's message store is full,
  it picks which frame of its largest sender's batch to drop partly from what nearby phones say they hold. A nearby
  phone with its own proven identities can steer that pick to a particular frame, the newest included. It cannot
  change how many frames that batch loses, or reach a smaller one.

- **A build that names your MeshCore board shows who you change as a contact.** On a build that claims a
  MeshCore board (today only debug builds, behind `MESHCORE_PLANE`), your sealed profile carries the board's key to
  your direct contacts only. When you accept, verify, block or remove someone, the updated profile goes to that one
  person, as one sealed frame that names them as its recipient. A relay, a carrier or the Internet relay can't read it,
  but sees whose contact status you changed and when.

- **A build that names your MeshCore board proves it to your contacts, for good.** The same builds send your direct
  contacts your board's signature binding the board's key to your Knit identity, so a contact cannot claim your board by
  copying it from your profile. That signature is a permanent proof, which anyone who receives it can show to others,
  that your Knit identity runs that MeshCore board, and it never expires. It does not prove much more: a board on its
  default PIN signs for anyone in Bluetooth range while your phone is away, and a board's former owner keeps a valid
  signature, so two contacts can still both prove one board, and then Knit uses it for neither.

- **A build that sends your private messages across a MeshCore network shows who you message to that network.** On
  the same builds, a private message to a contact your board can't reach directly floods the MeshCore network once,
  then follows the path it learned through repeaters. Its content stays end-to-end encrypted, but the two boards'
  one-byte key hashes, its timing and its size reach every radio the flood reaches, and the repeaters it passes
  through are named in its header, which can show roughly where both boards are. A gateway that forwards what it hears
  to the Internet publishes all of this. Turning off *Private messages over LoRa* keeps private messages off the board.

See the README's *Security note* and [`docs/`](docs/) for the full threat model and design detail. Novel
issues **beyond** these documented trade-offs — key handling, the crypto envelope, signature
verification, the CBOR wire parser, at-rest encryption, memory-safety in the radio layer — are in scope
and welcome.
