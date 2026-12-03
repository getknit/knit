---
id: "2026-10.a5yj"
slug: a-contact-s-direct-internet-link-is-an-on-demand
title: "A contact's direct Internet link is an on-demand, long-range MeshTransport child"
date: 2026-10-18
topics: [mesh, spool, transport, privacy, wire]
---

# ADR 2026-10.a5yj — A contact's direct Internet link is an on-demand, long-range MeshTransport child

Status: Accepted (2026-10-28, the maintainer's call, after the signal-lane device run); on in release builds from 2.11.0
(the 2026-11-08 amendment). Proposed 2026-10-18 as a draft on
`exp/dht-links`; Phase 0 went 2026-10-27 (the go/no-go amendment below); Phases 1–2 are built and device-checked in
debug builds, and Phase 3's walkie trigger since (the walkie amendment below). Accepted ahead of the rest of Phase 3,
which still flips the release default: `BuildConfig.DIRECT_LINKS` stays off
in release, and the person's switch stays off by default, until then. Reads ADR 019 (the spool plane and why
`ScopeSync` is not a transport), ADR 2026-10.3tee (call signalling over sealed spool frames), ADR 2026-09.2ajk and
ADR 2026-10.fw8g (presence tiers), ADR 2026-10.kxnw (`CallLane`), ADR 2026-10.8t2y (the spool's gates) and ADR
2026-10.swvp (libwebrtc is `compileOnly`). It amends none of them: each holds as written, with the link beside it.

Two contacts on two radio islands, each with an Internet route, already meet through a spool. Every frame goes up,
waits and comes down. One Internet-connected member bridges a whole island both ways (SPOOL_PROTOCOL §1.2), so
reach is not what is missing. Four things are:

- **Latency.** A pull round is not a link, so a frame takes the spool's pace, not the network's.
- **Bulk.** An attachment over a ticket's `am`, or on a connection whose files gate is locked, never goes up
  (ADR 2026-10.8t2y, ADR 2026-10.s3ep). Large files reach a contact only by Direct Transfer, which needs the
  two phones side by side.
- **Live audio with no radio path.** A walkie with no mesh path needs a spool that sells casts to the pair (§7.7).
- **Metadata.** The spool sees the timing and the size of everything the pair exchanges.

The call work showed that the pieces for a direct link already exist. Each spool's hello hands out STUN servers
(ADR 2026-10.xkp4), so both phones can learn their reflexive addresses. A sealed spool cast carries short-lived
signals between a pair without storing them, and `CallLane` is a sealed, counter-nonce, per-direction framing that
has been checked on a call's Wi-Fi Direct leg.

## What changes

**The link is a `MeshTransport` child, not a `ScopeSync` feature.** ADR 019 kept the spool plane out of the
transport seam because "a scope has no neighbors". A direct link to one contact does have a neighbour, and that is
the whole point. Under `CompositeMeshTransport`, an Internet-link child gets the existing custody convergence for
free: `ForwardSync`, `StoreDigest`, `BlobExchange` and `MeshRouter.handOn` all run over whatever the seam reports as
linked. Bridging needs nothing new either. A frame that arrives over the link is re-served into each end's radio
island by the ordinary path, exactly as a frame pulled from a spool is (§9.4). The child declares
`shortRange = false`, like LoRa, so siblings ignore its sightings, and it gets a fifth `TransportKind` so
Diagnostics and the field log can tell it apart.

**A contact first.** A link opens only to a peer with a confirmed DM session (`RatchetSessions.exportedRoots`), whom
this person has written to or verified. A contact accepted only through the commons does not qualify. The link hands
the peer this phone's IP address, but for a contact that adds little: they already know who this person is, and
usually roughly where they live. So the switch is an ordinary opt-in, off by default and per phone. Its copy says, in
one line, that contacts it links with can see the network it connects from. It is not a warning screen. Strangers are
a later mode with stricter rules (below), not ruled out.

**On demand, never standing.** A NAT mapping on cellular needs a keepalive every 15–30 s, and each one keeps the
cellular modem in a high-power state for seconds. A standing link to every contact would cost more than the spool
socket it was meant to beat. A link opens only when there is something to move:

- custody holds frames addressed to that contact, or to a group both are in, and no radio carries them;
- a blob for them is over the spool's `am` limit, or every connected spool's files gate is locked;
- a walkie session has no mesh path.

It closes after a short idle, and its last state is never resumed in the background. Low-power mode (ADR
2026-10.d44b) opens none, and Pause holds none.

**What crosses is the pair's own traffic.** By default a link carries the frames whose scope is the pair's DM or a
group both are in, plus the blobs those frames name. The digest it exchanges is filtered by the same rule at both
ends, so neither side reads the other's filtered-out frames as a gap. The Nearby room never crosses: it is a
proximity semantic, and the spool plane already excludes it for that reason (§1). A full custody bridge, carrying
strangers' sealed frames, is the stranger mode below.

**Presence stays honest.** A peer on the link reads as the long-range tier in `ui/Reach.kt`, the same as spool
presence. It is never `Direct`, never "nearby", and never "met" or "handed straight to" on Your mesh (ADR
2026-09.2v2t). `MeshController.neighbors` is the short-range set by ADR 2026-09.2ajk, so the composite keeps the
link's peers out of it the way it keeps LoRa's out.

## Strangers: a later mode that never names the phone

A stranger on the street already takes this phone's whole sealed custody store over the radios, and gives it theirs.
A stranger over a direct link would get the same sealed frames, so the content is no worse. What changes is what
surrounds those frames, and each difference has its own answer:

- **The physical bound goes.** Over the radios an observer must be within about 100 m, and only while there, so
  watching many people costs people or hardware in many places. Over the Internet one cheap crawler sees every phone
  that opted in, from anywhere, unseen.
- **A permanent identity meets a location history.** The node id is a long-lived key. A crawler that records node
  id → IP over time builds home, work, carrier and city, plus a home IPv6 prefix that barely changes. A web visit
  hands one IP to one chosen server, with no lasting identity unless the visitor signs in.
- **It needs a public directory.** Strangers can link only if phones publish addresses where strangers can look,
  whether on a spool or a DHT, and that directory is what a crawler harvests.
- **Exposure costs money.** Whoever holds the address can flood the phone and spend its cellular data, and the frame
  parser becomes reachable from the whole Internet, not just from people within radio range.

So stranger links are a separate opt-in from contact links, built only once all of these hold:

- the link authenticates with an ephemeral key, never the node id;
- the rendezvous keys rotate and cannot be linked to each other or to a node;
- IPv6 temporary addresses only;
- Wi-Fi only by default, with a per-link and a daily data cap and a rate limit at the socket, ahead of the parser.

One leak survives all of them. A peer can guess which frames in the bag are this phone's own (its profile, the
freshest authored frames) and tie them to the address. That is weaker than naming the node, but it is not nothing.
Only an onion route closes it, and Tor is still deferred (`.agents/memory/roadmap.md`). The copy for stranger mode
says this.

## Rendezvous: the spool now, a DHT later

**The offer and the answer ride a spool cast in the pair's DM scope** (§7.7, `ScopeFrames.castEligible`): signed,
sealed to the scope, never stored, never answered by the spool. They carry a fresh nonce and the candidates:

1. this phone's IPv6 global addresses, temporary ones preferred;
2. its IPv4 reflexive address, learnt from the hellos' STUN under `call/StunServers`' URL rule;
3. its host addresses, so two phones on one LAN link without the NAT.

A spool that will not take the cast (an `ent` spool without a ticket for bit 3, ADR 2026-10.8t2y) means no link
through that spool. Falling back to a sealed ctl in a chat frame would put a stale, address-bearing offer into
custody and onto the radios, so it is ruled out. A peer whose capability bit is absent is never offered a link.

**A DHT is the recorded design for phones with no spool, deferred until such phones ask for it.** A BitTorrent
Mainline DHT mutable item (BEP 44, Ed25519-signed) under a key derived from the pairwise root and an hour bucket can
hold the same sealed candidates. Rotating the key every bucket stops a crawler from linking one pair's announcements
across time. The phone performs lookups and puts only. Running as a full DHT node would mean answering strangers'
traffic around the clock, which no battery budget allows.

## The path and the lane

**UDP, IPv6 first, no TURN.** Both ends send to every candidate pair at once, IPv6 pairs first. On IPv6, sending at
the same time opens both stateful firewalls. IPv4 hole punching works through endpoint-independent NATs and fails
through symmetric ones, which much of cellular CGNAT is. A punch that has not answered in about ten seconds gives up,
and that contact backs off. The fallback is the spool, never a TURN relay: TURN is a spool with fewer guarantees and
its own credentials.

**The lane is `CallLane`'s shape over datagrams.** One AES-256-GCM key per direction comes from HKDF over the
pairwise root and both offers' nonces, under a label used for nothing else, so a lane key never proves a call, a
transfer or a scope. The nonce is the frame's counter, and the AAD binds both node ids. A small reliability layer
underneath (ordered delivery, acks, retransmission and a congestion window that backs off on loss) gives the link the
byte stream that framing on the radio links already expects.

**No libwebrtc and no new native code.** A WebRTC data channel would bring ICE for free, but release builds ship no
libwebrtc (ADR 2026-10.swvp), and making it `implementation` is ruled out. The release APK is also byte-reproduced by
F-Droid, so a native QUIC stack is out too. A pure-JVM QUIC library is the one alternative the spike weighs, on its
license and its reproducibility.

## Alternatives a reader reaches for first

- **Teach `ScopeSync` to talk to peers.** That puts a neighbour into the plane ADR 019 built around having none, and
  rebuilds custody convergence beside the copy the transports already share.
- **DHT first.** It adds a public network's crawler exposure and a battery cost in order to solve rendezvous, which the
  spool already solves for every phone that has one.
- **Open stranger links with the node id as the link identity.** That builds the crawler's node id → IP directory
  for it. Stranger links wait for the anonymous identity above.
- **Carry the Nearby room over links.** That turns "Nearby" into "anyone online".
- **TURN as the fallback.** That relays the same bytes the spool would, through a server that guarantees less.

## What it costs, and the traps

- **The peer learns this phone's IP address.** For a contact that is a small price, opt-in and stated in a line.
  For a stranger it is not small, which is why that mode waits for an identity that never names the node. The spool
  still sees that an offer was cast, and when.
- **The success rate is unknown.** Cellular-to-cellular IPv4 may mostly fail. The spike must record, per attempt,
  which candidate pair answered and on which network types, before anyone promises the feature.
- **Energy and data.** Keepalive energy is measured with `scripts/battery-trial.py` before the idle timeout is
  chosen. Filtered digests keep convergence traffic to the pair's scopes, but a large group's backlog over cellular is
  still real data.
- **The presence trap.** The first thing that breaks is a link peer leaking into `MeshController.neighbors` and
  showing as Direct. A test pins it.
- **The wire.** Offer and answer are two additive messages inside the sealed cast, plus a capability bit, under
  WIRE_COMPAT with golden vectors. The iOS port implements both as a paired change.
- **The tests owed.** A pure open/close policy with JVM tests. A mesh-lab scenario in which two radio islands with
  no spool path converge through one lab Internet link and end in `assertConverged`. A scenario in which the room and
  a stranger's frames stay on their island.

## Amendment 2026-10-27 — the signal's seal and the lane's keys

Status: stands (2026-10-27, at the go/no-go below). From the crypto design pass on the Phase 0 spike; built as written
and trialled on the lab phones.

**The lane keys come from both signals, not from the pairwise root.** Each signal carries `k`, 32 bytes drawn fresh for
that attempt, and `key(dir) = HKDF-SHA256(ikm = kOffer ‖ kAnswer, salt = linkId, info = label ‖ offererId ‖
answererId, L = 32)` with the label `knit/link/v1/lane/o2a` or `…/a2o` and both node ids as canonical bytes in role
order (`mesh/crypto/LinkKeys`, `docs/DIRECT_LINKS.md` L-5-1). The text above said "HKDF over the pairwise root and both
offers' nonces". A drain window can hold two roots and the ends need not agree which one cast the signal, so naming a
root would have needed a rule for it; two fresh `k`s sealed under the pair's ratchet are already secret to the pair, and
no root or scope id means a lane key proves nothing about a call, a transfer, a scope or the session.

**The signal is sealed only under a confirmed session, and opened only over one.** The sender seals with
`RatchetSessions.sealDm(confirmedOnly = true)` and asks `ScopeSync.canCast` first, so a cast nobody takes and our own
unanswered init or reset never move the ratchet; a null seal is no attempt, never a fallback. The receiver takes a
signal only from a spool's cast, signed, from an accepted, unblocked sender whose session it holds confirmed, and only
in a build that wires links; an OFFER whose stamp is more than `MAX_FUTURE_SKEW_MS` from its own clock is dropped
after the open (counted `LINK_STALE`), and an ANSWER is judged by its link id alone (`docs/DIRECT_LINKS.md` L-2-4). A
failed open is never reset evidence (`onRatchetFailure(authenticated = false)`): a reset racing an OFFER leaves it
unreadable as a matter of course. Whether this person wrote to or verified the contact is the offerer's consent rule,
asked by the link layer before it offers, never at receipt, so the rule cannot differ between the two ends.

**Device trial passed 2026-10-31, 23:17 to 23:26** (the reset-mid-offer trial the crypto design pass named), on the P9
offering and the P7 answering, both on the home Wi-Fi, the P7 with Bluetooth and Wi-Fi Aware off, both on spools with
`sig`. A reset was forced with `…debug.RATCHET --es reset` four times. With the P9's own reset unanswered, its offer
answered `NOT_QUALIFIED` and nothing was gathered or sent; the reset was answered in about 4 s and the next offer came up.
With the P7 forcing a reset 0, 250 and 600 ms after the P9's offer, the 0 and 600 ms runs ended `NO_ANSWER` (the
answer was never sealed) and the 250 ms run came up because the answer was sealed first. Every session was confirmed
again before a later link came up. Each phone logged exactly one reset request per forced reset and none of its own,
so no link frame fed the reset heuristic. A DM each way crossed afterwards and was ticked. The new `RATCHET_EPOCH_GONE`
and `RATCHET_AEAD_FAIL` drops were custody re-serves from the eras the resets retired (`reset gate: … pre-era`).
One finding is outside this ADR: in the 250 ms run the P9 dropped the P7's reset init, its first sight of it, as
`DUPLICATE se=1 pe=0 n=0 init=true`, 20 s after adopting the P7's previous reset. The P7 stayed unconfirmed for more
than 5 minutes, until the 600 ms run's reset was adopted. That is a ratchet issue, not a link one: the link only carried
the frame. It was filed as #251 and fixed in ADR 2026-11.sfms. The trial ran again on 2026-11-01 with the fix and passed
every case above, with each forced reset spaced a minute apart and no session left unconfirmed.

## Amendment 2026-10-27 — no standing keepalive

**A link sends no keepalive; it closes when idle, and only a held link keeps itself alive.** The text above sized the
cost of keeping a NAT mapping as "a keepalive every 15–30 s". Measured on two lab phones with the keepalive switched off
(`…debug.LINK --es op quiet` + `gaps`: after each idle gap, one echo out, then an echo asked of the peer after the same
silence on both ends), an idle path lived far longer: cellular ↔ home Wi-Fi over IPv6 survived 2 min both ways and was
dead at 4 min (the home router's IPv6 firewall), and cellular ↔ cellular (T-Mobile, IPv6) survived every gap up to
4 min. From 60 s of silence the first datagram came about 2 s late: the modem waking, not a lost path. The IPv4 path
(home NAT ↔ NAT64) was not measured; both runs came up over IPv6.

So a link that has carried no DATA either way for 60 s closes with a BYE (`LinkSession.IDLE_MS`), well inside the
shortest life measured, and nothing needs a keepalive while there is work: the work refreshes the mappings, and the
stream's own acks show a dead path. A live session that must outlast its pauses — a walkie, whose next burst cannot
wait out a fresh punch — **holds** its link (`DirectLinks.hold`): a keepalive after 90 s with nothing sent, under the
2 min the home router kept, and an end after 200 s hearing nothing. That is a quarter of the modem wake-ups a 20 s
keepalive costs, and only while the session is open. The keepalive battery trial the text above owed is replaced by
these measurements; the IPv4 path's mapping life is still owed before the numbers are relied on everywhere.

## Amendment 2026-10-27 — the stream is our own ARQ

Status: stands (2026-10-27). Measured on the lab phones over one home Wi-Fi and from Wi-Fi to T-Mobile LTE;
cellular to cellular is still to be run.

**A link's byte stream is a small ARQ of our own over the lane's DATA datagrams** (`mesh/inet/LinkArq`,
`docs/DIRECT_LINKS.md` §6): numbered segments of at most 1096 bytes in datagrams of at most 1200, every datagram
carrying the receiver's ack, its ranges and its window limit (512 segments), loss by three later transmissions acked or
time since it went, never by a timer (RFC 9002), and NewReno's AIMD over segments, paced across the round trip. A
retransmission is a fresh lane seal. It sits behind one seam, `LinkStream`, which yields the `LinkSocket` that
`FramedLink` and `LinkHandshake` already run over unchanged, so the choice below can be revisited without touching the
session or the framing.

**What it moves.** Two phones on one home Wi-Fi (`…debug.LINK --es op bulk`) moved 2–4 Mbit/s unpaced, losing about 1 %
on the air (no socket-buffer drops at either end) to windows sent back to back at an access point holding frames for a
phone in power save. Paced, 3.5–4.3 Mbit/s, one 16 MB run with no retransmission. What caps it is random air loss
(about 0.14 %) against a window that halves on each loss, at a round trip that rises from 14 ms idle to 70 ms under
load: enough for the links' work, and well past what Bluetooth carries. A gentler decrease or a delay-based controller
is the lever if a later need asks for more.

**Cellular: loss is judged from acks, never from a timer.** The first build timed out the way TCP's RFC 6298 timer does:
on expiry it presumed every segment in flight lost and dropped the window to two. P9 on Wi-Fi to P7 on T-Mobile LTE at
poor signal (round trip 400–500 ms) moved 1 MB in 86 s and 4 MB in 574 s (0.05–0.09 Mbit/s); 165 of the 181 segments it
sent again had not been lost, their acks only late — a cellular path's delay spikes fired the timer over and over, and
each expiry threw the window away. The stream now follows QUIC (RFC 9002): a segment is lost only when acks show it
(three later transmissions acknowledged, or 9/8 of a round trip since it went while a later one was), and the timer only
sends two probes that ask for an ack, doubling, leaving the window alone; only losses found after three expiries in a
row take it to its floor. On the JVM, acks stalled two seconds without loss now cost two probes per expiry and nothing
else, where the old timer presumed ~500 segments lost and finished at half the speed. The same pair over the same
carrier, the P7's reception better that afternoon (round trip 90–140 ms), then moved 1 MB at 3.4 Mbit/s and 4 MB at 4.3
and 1.7 Mbit/s with no more than two probe timeouts a run. The phones also showed the stream had sent its datagrams
after letting its lock go, so two threads' batches could cross on the wire and the receiver's ack for the later one
declare the earlier lost (17–34 spurious losses a 4 MB Wi-Fi run); it now sends under the lock, in the order it numbers
them (0–2).

**Kwik was weighed and set aside.** `tech.kwik:kwik` 0.12.1 (LGPL-3.0; agent15 LGPL-3.0, hkdf Apache-2.0, siphash
MIT) is pure Java, about 280 KB of dex after R8, and its R8 output was byte-identical across runs. On a desktop JVM it
moved 10 MB over loopback at 36–46 MB/s over a socket the caller had bound, with a pinned self-signed P-256 certificate.
Made to work here it would need:

- **A patched fork.** Its server, which one end of every link must be, builds a `MemoryWatcher` on
  `java.lang.management` (absent on Android) and calls `Duration.toSeconds()` (API 31, not backported by D8). Both are
  small patches, but an LGPL fork to carry and for F-Droid to build from source.
- **QUIC inside the lane.** Run bare, its server turns off connection migration, so a NAT that rebinds the peer ends
  the link, and its TLS authenticates one way: the server never asks for a client certificate and takes no external
  PSK. Both go away if a wrapper socket seals QUIC's datagrams in the lane and shows Kwik a fixed peer address while the
  session follows the peer underneath, but then its TLS is a second handshake round trip and a second key schedule
  over keys the signal already seals, in a stack its own readme calls unreviewed.

On Android alone that is about the effort of `LinkArq`. **What decides it is the iOS port**: knit-ios ports §6's six
clauses (about 600 lines), where QUIC would need a stack on iOS that interoperates with Kwik inside our lane, and
Network.framework's QUIC owns its own UDP socket and cannot ride a punched, sealed path. Two more weigh the same way:
Kwik also halves its window per loss, so on these phones it would meet the same ceiling, and the link's idle close and
answer budget need to know when real traffic moved, which is a few lines in a stream we own and awkward through a
library that runs its own threads and timers. Kwik's loss recovery is the model `LinkArq` follows; the seam stays so a
QUIC stream can replace it if knit-ios takes up a QUIC stack anyway, or the links come to need many streams.

**For Phase 1:** `FramedLink`'s HELLO and digest are DATA to the link, so once a transport runs over the stream every
link that comes up "carried data" and none idles out while `FramedLink` sends anything. The transport child must tell
the link when real traffic (a frame or a file) moved, and the idle close and the empty-answer budget count that instead.

## Amendment 2026-10-27 — custody and blobs over a link

Status: stands (2026-10-27); the owner made a link delivery proof (ADR 2026-10.vy27). Its "link round that moves
nothing" bullet is superseded by the 2026-10-29 amendment (a push the peer did not keep).

A link is in `MeshTransport.neighbors` (a link to send on) and never in the radio set (`MeshTransport.radioLinked`,
`CompositeMeshTransport.shortRangeNeighbors`). Every blob and custody rule that meant *near* now reads the radio set, and
every answer to something that crossed a link stays inside the link's rule (`PairView`, `docs/DIRECT_LINKS.md` L-7-2):

- **A digest is answered by the plane it crossed.** `ForwardSync.onDigest` answers one stamped `TransportKind.DirectLink`
  through that link's `PairView`: only frames its view admits, a key only for a sender whose profile it would admit,
  `onServed` only for a frame sent, and nothing at all when the link went between the digest and the answer. Never by
  which plane holds the peer at reply time: the peer filtered its digest by the same rule, so an unfiltered answer pushes
  everything outside it as a gap, and a radio dropping mid-answer would carry it out over the link.
- **A link round that moves nothing pushes nothing** (`LinkPushRounds`). Two filtered views can differ for good — the
  per-sender quota, the global cap, a frame dead on arrival, a receipt's tombstone — and an answer to an unchanged digest
  pushed the same frames each re-offer, each one link use, so a link that only kept itself in sync never idled out. Keyed
  on the pair (their digest, our pushed ids), never on a reason; ended by either set moving, a link-up — a newcomer, or
  any link the link plane adopts, a replacement under a peer that stays a neighbour included
  (`MeshManager.onDirectLinkUp`) — or the receiver's seen window (`SeenSet.DEFAULT_TTL_MS`). A memo of what we sent, never an input to custody or the digest. Radio digests
  are untouched.
- **A link's peer is asked last and only for what the link carries.** In `BlobExchange` a neighbour no radio holds ranks
  after every radio rank in the blind round (`Rank.Internet`) and after every radio plane among holders (`Tier.Internet`),
  author included — a free radio copy goes before one that costs two data plans. It is queried and asked only for a blob
  `PairView.admitsBlob` admits, and a query that came over a link is answered for those blobs only, since the link drops
  a whole control frame naming one it does not carry and the asker would wait out a grace on a question that never left.
  A hash whose message row is not written yet costs one round, never a strand: the database re-arm re-reads the rows.
  An ask that came over a link for a blob it does not carry is neither served nor echoed (`BlobEvent.LinkRefused`): the
  link would refuse the file, and an echo would spend our radios on bytes nothing can hand on.
- **A link's copy never parks behind a radio feed** (`MeshTransport.fileRidesInternet` in `ridesSharedBudget`): it shares
  no radio's pace, and parked it had no rate to go beside on, idled its link out and was dropped. The link plane reports
  no `fileFeed`, so no radio asker waits behind a link's copy either.
- **A link's delivery is proof, as a radio's is** (ADR 2026-10.vy27; the owner's call of 2026-10-27, reversing this
  amendment's first draft, which held that a link is never proof). The recipient holds the bytes whichever plane
  carried them, and refusing the proof cost one more Internet copy — the author's spool upload — per DM photo sent over
  a link. Both ends of a link opted in, so it adds no impostor or trust gap beyond the one vy27 already accepts (the
  holder query's answer is unsigned, `docs/SPOOL_PROTOCOL.md` §10.4). One rule at both ends, `DeliveryPlane.provesHold`
  (a radio or `DirectLink`; never LoRa or a spool): a file off a link notes `noteRadioArrival` ahead of the store and
  records its holder row under `DeliveryPlane.DirectLink`, which `recordHolder` and `heldInPair` admit; `confirmHeld`
  (and the deferral's `canAskHolder`) asks a link's peer too, for the hashes its link carries (`PairView.admitsBlob`),
  since the link drops a whole control frame naming one it does not and the proof round would wait out an answer to a
  question that never left; and an answer over the link is taken as proof and recorded under its plane. Proof is who
  holds, never who is asked: a link's peer still ranks last for the bytes (`Rank.Internet`, `Tier.Internet`).
  So that the proof can spare the upload at all, a live link is the §9.5 deferral's other sighting
  (`AttachmentDeferPolicy`'s `directLinked`, wired from the neighbours no radio holds): without it a photo to a
  recipient only a link reaches went up in the round its send woke, before the recipient could fetch it. With it the
  send waits out the 60 s ack grace and one proof round, asking each round, and the link's answer settles it; the
  recipient's own link arrival holds its heal rounds until its record lands. The sighting is read live and never
  stamped into the radio window (`lastSeen`, 15 min): it ends when the link idles out or closes, and the next round
  pushes. A link's receipt is not a radio's (`carriedByRadio` reads `shortRange`), so when the only evidence is the
  link, nothing but proof holds the photo past the grace and the proof round. Radio evidence is another matter: a
  receipt that came over a radio before it left (`carriedByRadio`), or bytes a radio or the link handed the recipient
  (`arrivedOverRadio`), holds the photo for as long as the link stays up, exactly as a radio sighting would, and up to
  last call. That hold ends by itself in the common case — the link carries the recipient's fetch and the proof query,
  and the link idles out once nothing moves — but a recipient that never fetches over the link (a fast-only want, ADR
  2026-10.js2p) keeps it held while the pair's chat keeps the link up. The set feeds that gate alone; presence, Your
  mesh credit and walkie paths still read the radio set.
- **The link's blob rule reads every conversation naming the hash** (`LinkScope.addresseeSetsOf`,
  `MeshManager.blobAddressees`, `MessageDao.conversationsOfAttachment`). One sealed picture is named by several when it
  is forwarded (ADR 2026-10.mptm), and reading the first row refused a picture forwarded from a group the peer is not
  in into the pair's DM: no proof query, no ask, no file, and a deferral that held a proof round on a question that never
  left. The deferral's `canAskHolder` is per hash for the same reason, the same test as `BlobExchange.reaches`.
- **A carrier's pull is held back by the radio set** (`CarrierPullPolicy` via `rewantMissingBlobs` and
  `InboundPipeline.onCarriedFrame`): a recipient only a link reaches cannot fetch a carrier's copy over it, since the
  link carries an attachment addressed to both ends only.

Left as it was: a fast-only want (ADR 2026-10.js2p) neither asks nor serves over a link, which has no Wi-Fi Aware route. (Changed by the 2026-10-31 amendment: an unmetered link is a fast route.)
Whether a large attachment over the user's Bluetooth limit may ride a link (cellular data) is a question for the
link's own data policy, not decided here.

## Amendment 2026-10-27 — the link as a transport

Status: stands (2026-10-27); the owner confirmed the co-member rule below.

**An up link's stream is one more child of the composite, last, and not a radio** (`mesh/inet/DirectLinkTransport`,
`docs/DIRECT_LINKS.md` §7): the radios' own `LinkHandshake` and `FramedLink` run over it, the offerer writing the first
HELLO. `TransportKind.DirectLink`, `shortRange = false`, `viaInternet = true`: the composite keeps its peer in
`neighbors` (a link to send on) and out of every short-range set (`shortRangeNeighbors`, `radioLinked`), so a contact
reached this way is never nearby, met, a walkie's radio path or Your mesh credit, and a live link never hides radios
the user turned off (`health` leaves it out). What arrives over a link records `DeliveryPlane.DirectLink` (6), shown
as the link's own (the 2026-10-28 amendment below), never as over the Internet.

**What crosses is filtered at the link, both ways, by one rule** (`LinkPairFilter`, one snapshot per peer in
`LinkView`): frames addressed between the two; either one's profile or a ratcheted DM between them; a shared group's
frames by the spool's group rule; key requests within those; blob control frames out only when every hash belongs to a
conversation addressed to both ends; and digests by the same rule over the ids' custody envelopes. A file goes out only
when it is an attachment addressed to both ends or our own avatar, and comes in on the same terms (or as an avatar).

**Frames addressed between two members of a shared group cross too.** Without them a shared group works across a link
only for the two ends' own posts: a third member's sender-key seed to the peer, and the peer's delivery tick back to
that member, are DM-form frames between co-members, sealed, and a sealed frame cannot be told from the two members'
DMs to each other. So the rule admits any frame whose sender and recipient are both in the founding roster of a group
the pair shares — which widens "the pair's own traffic" to their shared groups' members, whose sealed DMs this phone
already carries for them by radio. The lab's two-island scenario (`DirectLinkLabTest`) converges the group on all
three only with it.

**Use is content.** Only a content frame or a file sent or taken keeps a link from its idle close (`noteUse`;
`LinkSession.dataIsUse` false under a transport): the handshake, digests, the stream's acks and the blob exchange's
control frames do not, and a link moving a file is busy and never idles out mid-stream. Known gap: the 60 s re-offer
round's key requests, owed ticks and unacknowledged group seeds are content frames, so one owed forever would keep a
link from idling out (#225, to revisit).

## Amendment 2026-10-27 — the spool first, a link as the last resort

Status: stands (2026-10-27); the owner's call, after weighing link first.

**A link is offered only when the spool has not delivered** (`LinkDemand`, `LinkDemandPolicy`, `MeshLinkPending`;
`docs/DIRECT_LINKS.md` L-7-7). A spool this phone holds open already has its WebSocket up, and carries a message and
its tick back within seconds, so it goes first. A contact is offered a link when a DM of ours to them, or a post of ours
in a group they are in, has gone 20 s without their tick. Two more conditions apply: no radio links them, and no link
to them has been up since the message was sent.

- **The bulk trigger, at once:** a DM attachment of ours that every connected spool carrying the pair refuses to take
  (no attachments, over its budget or the ticket's chunk limit, our uploads locked or spent) and that the recipient is
  not proved to hold. The spool cannot carry those bytes at all, while the cast still goes: this is the case a link is
  for (`MeshManager.attachmentStuck`, `ScopeSync.refusesUpload`).
- **The window:** only messages from the last 15 min count, since a link is for a conversation going on now.
- **The limits:** one offer per contact at a time, and at most two links up or offered at once.
- **Resting:** a refusal that sent nothing rests the contact a minute; a punch that failed rests on its backoff.

Low-power mode now offers and answers none: `DirectLinks.enabled` reads it, as the plane's switch already did.

"Link first, the spool after" was weighed and set aside. In it, sending to a contact offers the link at once, and the
spool's copy waits up to 30 s for the link to have its chance. It would save the spool's timing view of a live
conversation. But it holds every DM back behind a cast and a punch when the open spool would have delivered it in a
second, and the offer itself rides that same spool anyway. The spool's copy of what a link carried is unchanged:
it still goes up, as a radio-delivered DM's does.

## Amendment 2026-10-27 — Phase 0: go

Status: stands (2026-10-27). The go/no-go gate of the phased plan: the spike measured, on the lab phones, whether two
contacts' phones punch a path at all, and what a stream over it carries.

**Every pair class tried came up.** P9 offering P7, one attempt each:

| P9 | P7 | Path | Up after | Idle path held |
| --- | --- | --- | --- | --- |
| home Wi-Fi | home Wi-Fi | IPv4 reflexive (the router hairpinned), later host | 0.7 s | 4 min on keepalives |
| T-Mobile LTE (IPv6 + CLAT) | home Wi-Fi | IPv4 reflexive | 1.2 s | 3 min held; an IPv6 path there lived 2–4 min |
| T-Mobile LTE | T-Mobile LTE | IPv6 | 1.7 s | 3 min held; silent gaps of up to 4 min passed |

The controls held: a BYE closes the far end, a phone with links off never answers (NO_ANSWER at 15 s), and a phone
with no cast ticket cannot offer (NO_CAST) though it answers under the offer's hint. The stream (own ARQ, its
amendment above) moved 3.5–4.3 Mbit/s over the LAN and 1.7–4.3 Mbit/s with one end on LTE.

**Not measured, and why it is still go.** One attempt per class, one carrier, one home router: no two separate LANs, no
mix of carriers, no IPv4 CGNAT mapping life, and the home Wi-Fi's deprecated global IPv6 addresses are never offered.
A link that fails costs only a cast and a backoff, and the spool carries everything regardless (the spool-first
amendment), so a lower success rate in the field costs latency for bulk, never delivery. The rate is to be read from
the field log's `link_try` lines once testers run it, before Phase 3 flips the release default.

**The decisions the gate was to record are recorded above:** the lane keys from both signals' fresh `k`, never a root
(the seal amendment, standing now); the stream is our own ARQ; no standing keepalive; the link as a transport and its
custody and blob rules; the spool first. Phases 1 and 2 proceed in debug builds; the release default stays off, and the
person's switch off, until Phase 3.

## Amendment 2026-10-28 — how a link shows in the chat

Status: stands (2026-10-28); the owner's call.

**A link has its own face, not the Internet's.** A link between two phones on one network never leaves it (the Phase
0 trial's LAN pair came up on the host path), so "over the Internet" is wrong for it, where a spool always crosses
the Internet. The chat paints what a link carried with two vertical arrows (`Icons.Filled.SwapVert`) in place of the
relay's globe, and words it "Delivered over a direct link" / "Arrived over a direct link" (`planeGlyph`,
`deliveryLabel`), the same words Diagnostics' "Direct link" row uses.

**A file the link carried shows the link, whatever its message crossed** (`shownPlane`,
`BlobRepository.observeLinkHolders`). A photo's message usually rides the spool, while its bytes may only cross the
link: that is the bulk trigger's case, the one this feature exists for, so the person sees the link was what delivered
it. The evidence is the bytes' proof (ADR 2026-10.vy27), read where its plane is the link's:

- on the recipient, its own proof, written when the bytes arrived over a link;
- on the sender, the DM peer's proof, written when its answer to our holder query came over a link
  (`LinkHolderProof`, `MeshManager.proveStuckOverLinks`). Every demand round (10 s, only while the link plane runs, so
  never in low-power mode), each contact a link holds and no radio does is asked the ordinary holder query, through
  `BlobExchange.confirmHeld` and its gates, about each DM attachment of ours to them sent within the custody TTL that
  every spool carrying the pair still refuses and that is not proved held, read afresh from the database each round.
  Asking stops at proof, a gone link or the TTL, never at a count; a FETCHING answer is asked again. Never a group
  picture, never an attachment a spool takes: those it asks about only the link could carry. The spool's push-half
  deferral also asks a link peer, about a DM photo it holds back while the link is up (L-7-6), and that answer writes
  the same row; there too the link usually carried the bytes. The spool
  plane's next look (`reopenUploads`, the hourly recheck) then settles the upload proved, so a later files ticket never
  uploads a photo the recipient already holds. Nothing is asked at link-up: the recipient fetches after the link is up,
  so the first round, at most 10 s later, asks instead. A sender whose relay drops after the link is up stops asking
  until it reconnects (`attachmentStuck` reads no stuck photo with no spool connected).

Its limits, accepted: a group send of ours never shows the link, since no member is asked for proof (no member's
holding speaks for another); a DM peer that got the photo another way and confirmed it over a link reads as the
link's, the first proof standing; and the proof is the file's, so a picture forwarded under its sealed identity (ADR
2026-10.mptm) shows the link on every received row naming it, each served from the one copy that came over the link.

## Amendment 2026-10-28 — the offer and answer ride the signal lane

Status: stands (2026-10-28); the maintainer's call, on the signal lane's merge (ADR 2026-10.97vs; knit-spool ADR
2026-10.2q49). Verified the same day on the lab phones against the lab spool: a ticketless phone offered, and both
directions came up with the spool's counters showing sigs and no casts.

**A link's offer and answer go as sigs alone.** Until now the signal was cast-only, and casts sit behind a ticket on a
spool that sells them (S-7.7-6). A phone that held no cast ticket could not offer at all, and could answer only under
the offer's `ct` hint, which ruled out most free phones — the ones the bulk trigger is meant to serve, since a phone with
no files ticket usually holds no cast ticket either. The signal lane (`docs/SPOOL_PROTOCOL.md` §7.8) is a cast's lane
with no ticket in the way, and the spool stays content-blind. So:

- **The signal set admits `link`** (C-7.8-13), in the DM form alone: on the pair's own DM scope, the scope's two
  members in the direction of travel, never a group's scope, the pair scope or the commons (`ScopeFrames.sigEligible`).
- **Sigs are the only lane** (C-7.8-17): the frame goes as a sig through every spool that advertises sigs
  (`ScopeSync.sig` / `canSig`), and a spool without them carries no link signal. The cast set is the walkie's `talk`
  alone again (C-7.7-13, and `docs/VOICE_CALLS.md`'s copy, whose Phase 0 widening is undone), and `LinkSignal.ct`, the
  cast-ticket hint, is gone; an older build's `ct` is an unknown key and ignored.
- **No cast fallback.** It was built first — a sig where a spool advertised sigs, a cast elsewhere under the ticket
  rule — and dropped the same day by the maintainer: the fleet is upgraded to carry sigs, and the fallback's one use, a
  spool from before sigs, would have kept a ticket deciding who links. A pair whose only spool lacks sigs gets no link
  until it upgrades, and its messages ride that spool as always.
- **`LinkOutcome.NO_SIG`** replaces NO_CAST (the debug bridge, the field log's `link_try`): no connected spool that
  carries the pair's DM scope advertises sigs, so nothing was sealed or sent.

The spool sees two sigs on the pair's DM scope per attempt (§10.1), where it saw two casts before.

## Amendment 2026-10-28 — a walkie call rides the link

Status: stands (2026-10-28); the maintainer's call (Phase 3's walkie trigger). Built and lab-checked
(`InternetLinkLabTest`); a device trial over cellular is owed.

The third trigger in "On demand, never standing", a walkie session with no mesh path, is built. Until now a walkie
chunk to a contact on another island went only as a cast, which needs a spool that sells casts to the pair (S-7.7-6),
and a ticket on an `ent` spool (`docs/DIRECT_LINKS.md` L-7-8):

- **The call raises its link.** A walkie call already asks its transport to hold a link to its peer every 10 s, from
  the ring to the hang-up (`MeshTransport.holdLink`, `docs/VOICE_CALLS.md` C-3.11-8). The link plane answers the ask
  (`DirectLinkTransport.holdLink`, `DirectLinks.raise`) while the radios have no path to the peer
  (`MeshManager.talkRadioPath`, `di/DirectLinkWiring`). An up link is held 25 s past each ask
  (`DirectLinks.HOLD_TTL_MS`, `LinkSession.holdFor`), so it keeps through the pauses between bursts, lets go within
  25 s of the hang-up and idles out three minutes later (the idle-wait amendment). With none up, an offer starts on `offer`'s own rules: the switch,
  low-power mode, who qualifies, the sig lane, the backoff and the contact's answer budget. Both phones ask at the
  ring, so their offers cross as a rule, and the crossing had a hole the lab found: the higher id's offer could reach
  the lower id after its own link was up, and answering it closed that link without a word while the higher id kept
  sending into it. So the lower id drops an offer from the higher within 15 s of the link it offered coming up, and an
  offer superseded while it gathered never leaves (`docs/DIRECT_LINKS.md` L-2-5). Where the radios have a path, no link is raised or held, so a link never
  stands in for a radio.
- **No spool-first wait.** The spool-first rule above is for stored messages, whose spool copy is durable and ticked.
  A walkie chunk has no stored copy, and its spool form is a cast, live too and behind a ticket. So the walkie offers
  at the ring, and its chunks are cast meanwhile where a spool would take them.
- **A chunk crosses the link as it crosses a radio neighbour's:** alone, with `ttl = 0`, after any radio link to the
  peer (the composite's order), and with no cast beside it (`MeshManager.castsTalk`). The link is still never a radio
  path, so the peer's frames over it are no path evidence (`TalkRadioPaths`).
- **The listener counts it as the speaker's own way.** A chunk over a link counts with the radios' in the report
  (C-3.11-10), and only a cast counts as a relay's. Otherwise every burst over a link would read as lost by the radios
  and turn the cast on beside it. A link that loses or stalls bursts shows in the reports as a radio does, and the
  cast comes on beside it.
- **The call screen says so:** "No radio link to {name}. Going over a direct link", under the chat's two arrows
  (`TalkLink.DIRECT_LINK`). The diagnostics path, and the field log's `talk` line, read `Direct link`
  (`TalkPath.DIRECT_LINK`).

The link carries a chunk on its one ordered, retransmitting stream (`docs/DIRECT_LINKS.md` §6), with frames and files
on the same stream. That is accepted for now, with two costs named:

- **Head of line.** A lost datagram holds every chunk behind it until its retransmission, a round trip and a little
  more. The stream never reorders, so the player never skips a link's chunk for a gap: C-3.11-7's 500 ms wait needs a
  later chunk in hand. It waits instead, 400 ms prebuffered, and a burst plays late rather than torn. Audio is lost
  only to a stall past the player's 4 s end, and the reports then turn the cast on.
- **A file beside it.** A photo crossing the same link holds a chunk that comes after its file records.
  `FramedLink` puts a frame between a file's records, but the stream's send buffer (`LinkArq.SEND_BUFFER`, 64 segments,
  about 70 KB) is already written. Draining it takes about 0.15 s at the 4 Mbit/s the lab phones measured, and about
  0.6 s at 1 Mbit/s.

What would reopen it is a device trial over cellular in which either of two things happens. Bursts over a link play
later than the 400 ms prebuffer allows, or the reports turn the cast on beside a link that is up. The fix then is a
datagram of the lane's own for `talk`, sealed once, never retransmitted and never behind the stream, not a second
stream.

## Amendment 2026-10-28 — a declined offer, a file's whole day, and the receiving end's ask

Status: stands (2026-10-28); the maintainer's call, after a field miss the same day. Built and lab-checked
(`InternetLinkLabTest`); the device check is owed.

The miss: the P7, out in the field with no files ticket, sent the P9 a photo. Its demand offered a link at once, as
L-7-7 says. The P9's links switch was off, so it dropped each offer without a word. The P7 offered four times in eight
minutes (a 1, 2 and 4 min backoff), its 15-minute window closed before the 8-minute wait ran out, and the photo sat
unsent. The P9's switch went on in between, which changed nothing, since the P7 had stopped offering and the P9 had no
way to ask. Neither phone said anything to its person, and only the P7's field log recorded the attempts.

- **A switched-off phone declines** (`docs/DIRECT_LINKS.md` L-2-6, `LinkSignal.PHASE_DECLINE`). It answers an OFFER
  with a DECLINE: the offer's id, an empty key, no candidates, sealed and sent as an ANSWER is (`LinkSignals` admits
  that shape and no other keyless one).
  - **The offerer stops.** It ends the attempt at once with no backoff, and offers that contact again only for something
    newer than the decline (`DirectLinks.declinedAt`, `LinkDemandPolicy`): a message or file sent after it, the next
    walkie call, or the contact's own offer or link.
  - **The cost to the contact** is one fact it learns: this phone has links off. It already learns that a link was
    refused; it learns it sooner.
  - **Only the person's switch declines.** Low-power mode and a pause pass instead, sending nothing: they end on their
    own, and the offerer's backoff waits them out.
  - **Bounded.** A contact is declined at most `DirectLinks.DECLINES_PER_HOUR` (6) times an hour.
  - **Older builds.** One opens and commits the DECLINE, so both ends spend the same chain step, then refuses its shape
    at decode (`PAYLOAD_DECODE_FAILED`); its offerer times out as before.
- **A file no spool carries is offered for its whole day.** It is offered for custody's keep, 24 h
  (`LinkDemandPolicy.FILE_WINDOW_MS`), the window the sender's proof already used. Before, it shared the 15 minutes of
  an unticked message, whose spool copy is the real path.
  - **The backoff is capped at 30 min** (`PunchPolicy.MAX_BACKOFF_MS`, was 6 h). An offline contact therefore costs
    about fifty offers over that day at most, and a contact that comes back is asked again within half an hour.
  - **Messages keep their 15 minutes.**
- **The receiving end asks too** (L-7-9). A DM attachment of a contact's that the blob exchange still wants, that this
  phone holds none of, and that no plane is streaming in has `LinkWhy.WANT` called for it a minute after its message
  arrived, for 24 h, under L-7-7's other rules.
  - **Over the link, the photo's own ask reaches its sender**, the one phone sure to hold it.
  - **This is what makes the decline safe.** Once a decliner switches its links on, the sender has nothing newer to offer
    for. A sig that crosses one way only is no reason for it: a link needs an OFFER and an ANSWER, so a one-way lane fails
    whoever offers. Both ends offering at once is the crossing L-2-5 already settles.
- **Each end records what happened** (`docs/FIELD_LOG.md` `link_try`):
  - the offerer's line names its trigger (`why`: MANUAL, TICK, FILE, WANT, WALKIE), and its DECLINED outcome;
  - the answering end writes a line for every offer it does not answer: DECLINED, OFF (low-power or paused) or BUDGET.

  So the P9's side of that miss would have read as three declines, and the P7's as one.

## Amendment 2026-10-28 — a link waits three minutes before it idles out

Status: stands (2026-10-28); the maintainer's call, ahead of extensive field testing. Built and lab-checked; the
battery cost of the one keepalive is to be read in the field logs.

**An idle link closes after 180 s with no DATA either way** (`LinkSession.IDLE_MS`, was 60 s). In a conversation, the
next frame or file often comes a minute or two after the last, and an offer costs a sig round through a spool. On a poor
uplink that round took about 11 s in the 16:27 P7 run; the sig's new log line names the bytes queued ahead of it,
which will say whether the socket's queue was why. A link still up meets that frame at once.

The keepalive amendment's numbers set the rest:

- **A keepalive in the wait.** Three minutes outlast the shortest idle-path life measured (2 min behind a home router's
  IPv6 firewall). So within its idle wait a link sends the held link's keepalive, after `HOLD_KEEPALIVE_MS` (90 s) with
  nothing sent: one each way per idle wait, and still never a standing keepalive.
- **Silence is an unanswered question, not quiet.** The old rule ended any link that heard nothing for 65 s. Beside a
  180 s wait it would have ended every idle link silently before the idle close. Now a link ends `SILENT` when DATA it
  sent went unanswered for `SILENCE_MS` (65 s), counted from the first DATA it sent 1 s or more after the last datagram
  it heard (`ANSWER_GRACE_MS`), so an ack straight back is no question. A stream whose data is unanswered keeps probing,
  so a path dead mid-transfer is still found in about a minute, as the P7's was. Counting from the question, never from
  the quiet, lets the first frame after a quiet spell wait out its own answer: a modem waking from a minute's silence
  takes about 2 s.
- **A link that hears nothing at all** for `HOLD_SILENCE_MS` (200 s) ends too.
- **The Phase 0 gap measurement's links** stay keepalive-free, since a keepalive would refresh the very mappings they time.
- **A link idle a minute gives way.** Three minutes would hold each of the demand's two slots (`LinkDemandPolicy.MAX_LINKS`)
  three times as long, and a third contact's photo could wait minutes for an offer. So when both slots are taken and a
  contact waits, the link idle longest closes to make room (`LinkDemandPolicy.evict`, `LinkSession.EndReason.YIELDED`).
  It must have been idle `EVICT_IDLE_MS` (60 s) or more, and be neither held (a walkie's) nor moving a file. Under
  contention a link therefore lives about as long as it did before the wait grew, and two contacts never take turns
  closing each other's links.
- **Field logs say where an offer's seconds went.** Each offer of ours records its `sent` time (gathering, sealing and
  the handoff to the spools) and the bytes `queued` ahead of it on the busiest sig-carrying spool socket. An offer the
  spools refused after it gathered is recorded too, as NO_SIG with its `queued`: past `SpoolConnection.CAST_QUEUE_LIMIT`
  (64 KB, the typing cue's rule, which a link signal shares) an upload under way turns it away. Whether a link signal
  should skip that limit is left open until field logs show how often it does.

## Amendment 2026-10-29 — a push the peer did not keep is not pushed again

Status: Accepted (2026-10-31), the maintainer's call; #235. Built and lab-checked (`DirectLinkPushLabTest`, which
fails on the rule it replaces). Device trial passed 2026-10-29, 01:27 to 01:37 (P9 on cellular, P7 on Wi-Fi with its
radios off): each admitted gap frame crossed once at link-up, none was pushed again over six rounds, no DM doubled, and
the link idled out 180 s after the last real frame. Replaces the custody amendment's `LinkPushRounds` bullet.

The miss: on the 2026-10-28 device trial (P9 and P7, link only) the link never idled out. The P9's 200 own frames, its
per-sender bucket's whole quota, spanned 0.3–2.3 h. The P7's bucket for the P9, filled only through the link's view,
was not full, so it held older admitted frames the P9 had evicted. Each round the P7's diff pushed them, the P9 stored
each and evicted it in the same write (or its router dropped it as seen), and the next round found the same gap. The old
rule skipped a round only when both the peer's digest and our pushed ids were unchanged, and the P9's digest moved with
every frame it wrote, so every 60 s round re-pushed the lot, each frame link use. Any sender whose bucket the far end
fills from outside the view loops the same way, not only the author.

- **A push the peer's next digest still lacks is not kept** (`LinkPushRounds`, per link peer). We remember the ids
  each round handed to `MeshTransport.send` for that peer (handed over, never known delivered). On that peer's next
  digest each of them it lacks is marked not kept, stamped when it was marked. A later digest that still lacks it does
  not refresh the stamp, and one that shows it does not clear it, which would cost a push per eviction.
- **What goes out is the diff less what was not kept.** A round with nothing left sends nothing, and the key serve
  (ADR 2026-09.g64k) runs over that remainder only, so no key goes out for frames we no longer push. The remainder is
  recorded as pushed; an empty round clears it.
- **A mark lapses after the receiver's seen window** (`SeenSet.DEFAULT_TTL_MS`): the frame is pushed once more and
  judged again. A frame refused for a passing reason must not be stranded for the link's life: a group post whose seed
  rode behind it in the same round, a full `PendingInbound`, an old groups read on either end, a push the composite
  routed nowhere. Inside the window the receiver's router drops the repeat anyway. Doubling a frame's lapse each time it
  is judged again was considered and left as a follow-up.
- **Linking again clears the peer's memo**, from `MeshManager.onDirectLinkUp` alone (`ForwardSync.linked`), which the
  link plane calls as it adopts the link, ahead of the digests the link-up sets off. The manager's newcomer pass reset
  it too, after the first of those digests could have been answered, so each not-kept frame crossed twice per link-up
  (the chaos sweep's seed 649081629); that second reset is gone. An id our custody no longer holds leaves the memo, so
  it is bounded by custody; peers stay bounded at 64, least recent first.
- **Still a memo of what we sent.** It is never an input to custody, the digest's fold or a radio digest's answer, and
  every node's custody is what it was. The cost is one crossing of each such frame per link-up and per lapse, and a
  frame its digest crossed (pushed, then marked by a digest sent before it landed) waits one lapse if it was lost.

`DirectLinkTransport.crossed` not counting a frame handed back to its author stays, as defence in depth: it still covers
the first round after each link-up and each lapse, and a far end on an older build that re-pushes every round.

## Amendment 2026-10-30 — the stream holds its queue to a second of what it delivers

Status: Accepted (2026-10-31), the maintainer's call. Built and JVM-checked
(`LinkArqTest.aFrameWrittenBehindABulkOnADeepSlowPathWaitsAboutTheQueueBoundNotTheWindow`, which fails without it); the
device trial is owed. Adds to the stream amendment; `docs/DIRECT_LINKS.md` L-6-5.

The miss: on the 2026-10-30 trial (P9 on Wi-Fi, P7 on LTE at poor signal) the P7 sent the P9 a 3.3 MB attachment in
about 12 s, then a 3 MB video while its signal sank to a few kilobytes a second. For six minutes nothing else from the
P7 came out of the link, then sixteen chat frames in one second; two typing cues typed at 15:08:29 and 15:08:54 came
out at 15:11:35. The relay carried the messages, the receipts and the cues meanwhile, and the router dropped the link's
late copies, so nothing showed wrong, but the link carried nothing useful while a file crossed it. Nothing was lost: a
cellular uplink's buffer is deep, so the window grew to the receiver's whole limit (512 segments, about 560 KB) and
`SEND_BUFFER`'s 64 more waited behind it. `FramedLink` puts a frame between two file chunks, but the stream under it is
one ordered queue, and every frame waited behind all of it. The link's liveness counts datagrams, and the P7 was
sending, so the link read UP throughout.

- **What is in flight, and what a writer may queue ahead of the next byte, is held to `LinkArq.QUEUE_TARGET_MS` (1 s)
  of the measured delivery rate**, or two of the smallest round trips of it where that is more, and never under
  `PACE_BURST` segments. The rate is the largest sample of the last 5 s, each taken over a round trip of acks; a
  sample taken while the sender had little to send and its pipe was half empty counts only when it raises the rate. The
  round trip is the smallest of the stream's life, so the bound cannot creep up on its own queue. A writer is let past
  the bound while fewer than `PACE_BURST` segments wait, so the pace always has some. Before the first sample the window
  alone bounds it, as before.
- **A link feeds files in 4 KB chunks** (`DirectLinkTransport.LINK_CHUNK_BYTES`, through `FramedLink`'s pace with no
  rate), so a frame queued mid-file waits for one small chunk to get past the bound, not 16 KB.
- **Sender-local.** Nothing on the wire changes, and a peer that keeps its whole window in flight still interoperates.

`FramedLink`'s feed window (ADR 2026-10.5buf) was the first thing reached for, and set aside: it was built for a
Bluetooth stack's hidden queue, so it believes no drain over 64 KB/s and keeps no more than 64 KB written, which would
hold a link to about a seventh of what it moved on Wi-Fi, and it needs the receiver's reports to see a queue this
stream sees in its own acks. A delay-based controller in place of NewReno's window, and BBR's round-trip probe, were
left for a later need.

**The costs and the traps:**

- A path whose own round trip passes the bound (over a second, with no queue of ours) runs at the bound over that round
  trip, and the rate falls each window until the round trip comes back under it. The bound costs a bulk nothing below
  that, which the stream's throughput tests check.
- What is already in flight when a path slows sharply still drains at the new rate: the bound shrinks only what goes
  after. A path that falls from about 270 KB/s to 4.5 KB/s still holds about a minute of the old second.
- The link's liveness still counts datagrams, not progress, so a stream that has fallen behind is never closed or
  routed around. The relay's copies carry the pair meanwhile, and a cue that arrives late on a link alone would show a
  stale "typing…" for its 12 s.

## Amendment 2026-10-30 — a network change closes the link, and a file it cut is offered for again

Status: Accepted (2026-10-31), the maintainer's call. Built and checked on the JVM and in the lab
(`DirectLinksTest.aMoveToAnotherNetworkClosesTheLinkLeftOnTheOldOneAndAFileItCutIsOfferedForAtOnce`,
`aLinkThatGoesSilentMidFileIsOfferedForAgainAfterABackoffThatGrowsWhileLinksKeepDyingSo`,
`InternetLinkLabTest.aPhotoCutByTheReceiversMoveToAnotherNetworkResumesOverTheLinkHisWantRaises` and
`aPhotoCutByTheSendersMoveToAnotherNetworkIsOfferedAgainAtOnce`, each of which fails without its half). Device trial
passed 2026-10-31 (P7 on home Wi-Fi sending the P9 a 7.5 MB file no relay took, the P9's Wi-Fi turned off by hand
mid-file): the P9's link ended `ROUTE` mid-file at the switch with 1,060,864 B kept, its want offered again from cellular
41 s later (`why` WANT, up via `V4_REFLEXIVE` in 694 ms), the P7's answer replaced the link it still held, and the rest
crossed from that offset in 39 s. Amends the spool-first amendment and the file's-whole-day amendment;
`docs/DIRECT_LINKS.md` L-4-2, L-7-7 and L-7-9.

The gap: a link's socket is bound to the network that was the default when it was punched, and stays on it. When the
phone moves (Wi-Fi to cellular, or back), the link's sends fail or go nowhere, and only the silence bound found it: 65 s
after DATA went unanswered, 200 s for a quiet link. A new default network only cleared the punch backoffs. Then the
demand's rule that a link which was up had its chance at every row older than its end held the file it was moving to
that chance: a photo no spool takes, cut mid-file, was offered for again only for something newer, or carried by the
radios when the two met. The part that landed was kept (ADR 2026-10.wtyc), but nothing raised the link to finish it.

- **A new default network closes every link whose port is on the network the phone left** (`DirectLinks.onRouteChanged`,
  `LinkPort.onDefaultNetwork`, `LinkSession.EndReason.ROUTE`), with a BYE the old network may still carry, rather than
  wait out its silence. A route change that leaves a link's network the default closes nothing, so a network that
  blinks out of validation and back keeps its links.
- **A link that lost its path while a file crossed it does not count as up** (`DirectLinks.lastUpAt`): one that ended
  `SILENT` or `ROUTE` while its transport was moving a file (`LinkSession.endedBusy`). The demand offers for that file
  again: after a `ROUTE` at once, after a `SILENT` once the attempt backoff has passed, counted over the links lost
  that way in a row, so a path that drops every file is raised at most about fifty times over the file's day. A link
  that ends any other way, and a new default network, clear the count. The resumed copy goes on from the bytes the
  receiver kept.

Moving a link to the new network without a fresh punch (a new socket and a re-punch signal under the same lane and
stream, as ICE restarts) was the other way, and is left for a later need: a punch is a few seconds against a file's
minutes, and it would need a wire change.

**The costs and the traps:**

- The sender reads a file as crossing until its last chunk is written to the stream, which on a slow path is about a
  second of the path (the queue bound) before the end; a cut in that last second is not mid-file to the sender, and the
  receiver's want (L-7-9) asks for the rest. The lab's photo is sized so its writer is still blocked when the path dies,
  as on a slow path; on a fast one the whole file can be in the stream's buffers at once.
- The receiver's ask over the new link meets the sender's serve memo for the copy that was cut
  (`BlobExchange.SERVE_MEMO_MS`, 45 s) and is refused silently; the blob exchange's next round asks again. A move soon
  after the file started finishes up to a round later than it could.
- An attempt still punching from the old network when the phone moves is not closed: it ends with no path within its
  10 s and starts a backoff that the move cleared a moment before.
- A VPN keeps one network across the change underneath it, so no route change is seen, and its link lives or dies as
  the tunnel does.
- The receiving end's offer waits out its want's minute from the message's arrival (L-7-9), whenever the cut came: in
  the trial the cut was 21 s after arrival, so the new link came 41 s after it. The other end, which never saw the
  change, holds its dead link until that offer replaces it, or for its silence.

## Amendment 2026-10-31 — a link is a fast route for a large download, unless the network is metered

Status: Accepted (2026-10-31), the maintainer's call. Amends ADR 2026-10.js2p (a fast-only want) and this ADR's custody
and blobs amendment, whose "Left as it was" line it replaces; `docs/DIRECT_LINKS.md` L-7-9 and L-7-10. Built and checked
on the JVM and in the lab (`LinkDownloadLimitLabTest.aFileOverTheDownloadLimitCrossesAnUnmeteredLinkWithNoTap`,
`aFileOverTheDownloadLimitWaitsForTheTapOnAMeteredNetworkThenCrossesTheLink`,
`aWantHeldWhileMeteredRaisesItsOwnLinkOnceTheNetworkIsUnmetered`; `BlobExchangeTest`'s link-route cases (`aLinkOnlyHolderWifiAwareSightsIsAskedOnlyUnmeteredAndNeverArmed`,
`aFastOnlyWantReadUnmeteredWithNoStepIsLinkableFromThatRead` among them),
`CompositeMeshTransportTest`'s fast-only link cases, `MeshLinkPendingTest`'s held and linkable-later cases). Device trial
passed 2026-10-31 (P7 sending, P9 receiving with its limit at 5 MB, Bluetooth off on both, no relay taking the P7's
files; three 6 MB files): on home Wi-Fi the P9 held the want until the P7's FILE link came up, asked over it fast-only and
took the file in 9.4 s with no tap; on cellular it held the next `network metered` with the link up and nothing
crossed for 1 min 43 s, then the tap's plain ask took it over the link in 37 s; a third, held on cellular and left
untapped, was fetched fast-only over the P9's own WANT link 70 s after its Wi-Fi came back, in 7.5 s.

The gap: an attachment over the person's "Ask before large Bluetooth downloads" limit is a fast-only want, fetched on
its own only over Wi-Fi Aware. A link has no Wi-Fi Aware route, so the want asked nobody over it, a holder refused its
ask, and the composite never sent a fast-only copy down a link: the bubble showed "Tap to download" with a link up that
moves several Mbit/s. Worse, the receiving end's want (L-7-9) still raised a link for it a minute after it arrived, which
carried nothing for the file, and the link's having been up then kept a later tap from raising another.

- **A live link counts as a fast route for a fast-only want when this phone's network is unmetered**
  (`BlobExchange`'s `Candidate.freeLink`: `MeshTransport.fileRidesInternet` and not `InternetGate.isMetered`). Metered is
  Android's own flag: a network without `NET_CAPABILITY_NOT_METERED`. `TEMPORARILY_NOT_METERED` does not count: carriers
  set and clear it on some 5G plans without a network change. On a metered network the want waits for the tap as
  before, and once tapped rides the link like any want. A peer whose file rides the link here (`linkRides`: no
  high-throughput child holds it) is asked fast-only only from an unmetered network, whatever Wi-Fi Aware sights of it:
  the holder sends a fast-only copy down a link before it arms Wi-Fi Aware, so a sighting must not stand in for the
  plane the copy will take. The limit was set for Bluetooth's few KiB/s; on an unmetered
  network a link's cost is the sender's to choose, and an honest sender sends at most 8 MiB (files under the limit
  already rode links on cellular). A later direct send of large files will gate cellular itself, on the same seam.
- **Metering is read when an ask is decided, never mid-stream.** A fetch outstanding on a link peer runs to its end if
  the phone turns metered; only the next new ask reads it. A meter flip is never a link-up edge that clears a want's
  asked state, so a flapping flag costs nothing.
- **The holder serves a link peer's fast-only ask whatever its own metering** (`BlobExchange.refusesFastOnly`), and the
  composite sends a fast-only copy down the link when the link, not a radio, is the plane a file to that peer takes
  (`CompositeMeshTransport.sendFastOnly`, `file route: … over direct link (fast-only)`). Bluetooth still never carries
  one. The tap protects the receiver's data; an honest asker on a metered network never sends that ask.
- **The receiving end's want counts from when a link could carry it** (`BlobExchange.Want.linkableSince`,
  `MeshManager.attachmentWantedSince`, `MeshLinkPending`): its record for a plain want, the tap for a tapped one, the
  first look that finds the network unmetered for a fast-only one (a blob step, or the demand's own read: with nothing
  linked no step runs, and the link that read raises is the only way the file can come), and never while a fast-only
  want is held on a metered network. The WANT row's time is the later of that and the message's arrival, so a link that came and went while the
  want was held is no reason never to ask once it can be carried. A restart or the fetch sweep sets the time again at
  the re-arm: at most one more offer.

**The costs and the traps:**

- Two ends can read a peer's plane differently (the holder mid-dial on Bluetooth to an asker that sees only the link):
  the holder refuses the fast-only ask silently and the asker waits out its grace. Links are off in release, so build
  skew is limited to experiment builds.
- With a VPN up, `activeNetwork` is the VPN, which reads metered unless its app says otherwise: a fast-only want then
  waits for the tap even on home Wi-Fi. Conservative; a device check with a VPN is owed before anything reads the
  underlying network instead.
- The other asymmetry leaks: an asker that sees the holder over Bluetooth and Wi-Fi Aware's sighting, while the holder
  sees only the link, sends a fast-only ask the holder answers over the link, whatever the asker's metering. It needs a
  half-formed Bluetooth link on one end and a link up on both.
- A tapped want still waits the minute (`WANT_WAIT_MS`) from the tap before it raises a link, and a DM older than the
  file window (24 h) raises none.
- A phone that is metered keeps the sender's spool deferral held while the pair's chat keeps a link up (the custody and
  blobs amendment's "a recipient that never fetches over the link"): that sentence now holds only for a metered
  receiver.
- A HAVE answered before the phone turned metered is re-asked as a new ask, so it is held until the tap or until the
  network is unmetered.
- The lab composite has no high-throughput child, so its fast-only copy takes the composite's no-fast-plane branch to
  the link; `sendFastOnly`'s link branch is pinned by `CompositeMeshTransportTest` alone.

## Amendment 2026-10-31 — beside a radio, a link carries attachments only when neither end is metered

Status: Accepted (2026-10-31), the maintainer's call. GitLab #236. Amends `docs/DIRECT_LINKS.md` L-2-3, L-7-7, L-7-8 and
L-7-9 ("while no radio links them"), and adds L-2-7, L-4-3 and L-7-11. Built and checked on the JVM and in the lab
(`LinkBesideRadioLabTest`'s five scenarios; `CompositeMeshTransportTest`'s free-link cases, among them
`aLargeAttachmentBesideBluetoothRaisesAFreeLinkAndRidesItOnceItIsUp` and
`aRaisedLinkThatCannotComeHandsTheAttachmentToBluetoothBeforeTheGraceRunsOut`; `DirectLinksTest`'s beside-a-radio
cases; `LinkSessionTest`'s path-upgrade cases; `LinkBesideRadioLabTest.anAskerWaitsOutAHoldersLinkBesideTheRadioBeforeAskingAnotherHolder`; `BlobExchangeTest`'s `aBlindAskOfAHolderThatMayRaiseAFreeLinkWaitsOutItsLinkWaitBeforeTheRoundWidens`,
`aFreeLinkThatRefusesTheBlobIsNoFastRouteForIt` and `aFreeLinkComingUpBesideARadioAsksItsPeerFastOnlyForTheBlobItCarries`;
`BlobHolderQueryTest.aCarrierWhoseFreeLinkRefusesTheBlobRidesTheRadioAndParksBehindItsFeed`; the `linkSignalDeclineMetered`
vector). Device trial passed 2026-10-31, 14:22 to 15:06, on the P7 and the P9, Bluetooth-linked with no Wi-Fi Aware,
on `exp/dht-links` `f32a5eb55`. Both phones were on the home Wi-Fi; the P9's download limit was 5 MB.

- **A 2 MB file:** the P7 raised a `BULK` link (`HOST`, 519 ms), and the file crossed in 3.4 s. The P9 waited out the
  link's grace instead of fetching over Bluetooth, and the message itself crossed the radio.
- **A 6 MB file:** the P9 held it, then raised a `WANT` link (`HOST`, 553 ms) and fetched it fast-only in 7.1 s, with
  no tap.
- **The P9's Wi-Fi set to metered:** the P7's link for a 2 MB file was declined with `m` in 319 ms, both ends logged
  `METERED`, and the file went to Bluetooth at 406 ms. A 6 MB file was held as `network metered` with no offer, and
  after the tap it went over Bluetooth.
- **The path upgrade:** one link came up `V4_REFLEXIVE` and moved to `HOST` 112 ms later.

The gap: two contacts that a radio links and no Wi-Fi Aware carries (a phone without it, or with it off) moved every
attachment over Bluetooth at 5–10 KB/s, minutes per photo, while a link between them moves 5–6 Mbit/s (the 2026-10-31
trial). Nothing used one: the demand skips a radio-linked peer, the composite routes a file to such a peer over the radio
whatever else holds it, and a holder refuses a fast-only ask from it. The issue proposed "same LAN only": keep a link
for files only when it came up `HOST`. The 2026-10-31 trial ruled that test out: two phones on one Wi-Fi came up
`V4_REFLEXIVE`, a hairpin through the router, as often as `HOST`, since both probes go out in one round and come back
within milliseconds of each other. And `HOST` also covers 100.64/10 (carrier NAT, Tailscale), while routed subnets and
bridged WANs on one site cannot be told from a contact across town.

- **The test is the data, not the topology.** What "same LAN" was to protect is cellular data. Each signal carries `m`
  when its sender's network is metered as it signs (L-2-7, absent otherwise, so no byte moves on an unmetered network);
  a link is **free** when neither its OFFER nor its ANSWER carried it. Read once there and never again for that link,
  since a new default network closes the link anyway (the network-change amendment): a meter flip mid-link is never an
  edge, as the fast-route amendment reads it for asks.
- **Beside a radio, only a free link, and only for attachments.** The radio carries every frame for nothing, so a link
  to a peer a radio links is made only free: an end that sees the radio and is metered answers with a DECLINE carrying
  `m` — never read as links off, so the contact's other links are untouched — and an offerer that finds the answer, or
  its own network, metered ends the attempt before its punch; both record `METERED`. A link to a peer no radio links is
  made as before, metered or not.
- **The sender raises one for a large attachment** (`why` BULK, `DirectLinks.raiseBulk`, the composite's
  `raiseFreeLink`): 128 KiB or more, after Wi-Fi Aware will not arm, for a blob the link would carry to that peer, at
  most one attempt per contact, within the two-link cap, not while metered, and not within 10 min of the contact's last
  metered refusal (`METERED_RETRY_MS`), so a burst of photos costs one offer. The file waits up to 10 s for the link,
  detached from the inbound dispatch as a Wi-Fi Aware wait is, and the wait ends as soon as the attempt ends without one
  (a metered refusal, no path: `MeshTransport.freeLinkRaising`), so the radio takes the file then. The asker waits as
  long before it widens to another holder (`BlobExchange`'s `Candidate.linkMay`), or a carrier's Bluetooth copy would
  cross beside the link's. It counts on the pair alone (`MeshTransport.freeLinkMay`: the pair qualifies and the link
  would carry the blob), never on its own network, switch or backoff: a holder raises from its own state, and an asker
  that waits too long only widens later, where one that waits too short takes a second copy. A metered phone never
  offers beside a radio, its demand resting the contact as for any refusal that sent nothing.
- **The receiver raises one for a want over its limit** (`why` WANT, at once, without the minute's wait): only a want
  held for a fast route (`MeshManager.attachmentFastHeld`), which the radio cannot carry; a plain want is the sender's
  to raise for.
- **Per blob, not per peer.** A link carries only blobs addressed to its peer (L-7-4), so a free link is a fast route
  for a blob only when it admits that blob (`BlobExchange.besideRadio`, `ridesLink`; the composite's `freeLinkFor`): a
  carrier's pull rides the radio and parks behind its feed as before, and a copy the link refuses goes to the radio.
- **The punch prefers this phone's own network** (L-4-3). A link still goes up at its first ACK, then probes its
  preferred targets — a host one, or an IPv6 one inside this network's prefix — for one second more and moves to the
  first that answers, and on one it follows a datagram from elsewhere only after 3 s of nothing from a preferred one.
  Without it, the endpoint followed whichever late ACK came last, so `link_try`'s `path`, the first answer, need not
  have been the path data took; `link_end` now names that one.

**The costs and the traps:**

- A cellular router, a pocket hotspot or a satellite link that reports itself unmetered still sends the bytes over
  cellular when the path leaves the LAN. The path preference narrows that to the case where the LAN does not answer;
  it does not close it. The same gap the fast-route amendment accepted for asks.
- Two ends can see the radio differently: an answerer that does not see it answers a metered `m`, punches, and the
  offerer that does drops it, so the answerer's punch runs out its ten seconds and counts against the contact's answer
  budget. Bounded by the budget and by the 10-min retry.
- An older experiment build reads a DECLINE with `m` as links off and offers again only for something newer. Links run
  only between builds that advertise `CAP_INET_LINK`, which no release does.
- A copy already streaming over Bluetooth when a link comes up stays there: the holder refuses a re-ask for a copy in
  flight (ADR 2026-09.4tx5). A large file that started slowly finishes slowly.
- An Internet link now probes the peer's host candidates for one second after it comes up, about five probes each: a
  private address on this LAN that happens to be another device's gets those few sealed datagrams.
- The 10 s grace was measured for Wi-Fi Aware; the `file route: … after Nms` lines give a link's real setup time, from
  which a trial sizes it.
- An asker whose own links are held off (low-power mode, a pause, metered) still waits a link's grace on a holder that
  may raise one: a later widening when that holder never serves.
- The offer still rides a relay's signal lane (L-2-2): a pair with no shared relay has no link beside the radio either
  (GitLab #237). A peer whose own lane is down cannot decline, so the holder waits out its whole grace before taking
  the radio. The trial hit this when the P9 left Wi-Fi for a weak cellular signal: the P7 waited 10 s, and the offer
  ended `NO_ANSWER` after 15 s.

**2026-11-05 (#295): a fast-only ask ahead of the holder's end of the link is served.** A receiver's ask rides the radio,
so nothing orders it behind the holder's publish of the link it counts on, and the holder refused it silently, leaving the
file to the 60 s tick on an idle link. Each end's HELLO goes out after its own `DirectLinks` has the link up, so an asker
that has published proves the punch is up at the holder too, whichever end offered, and the holder reads that
(`MeshTransport.freeLinkComing`: `DirectLinks.freeLinkTo`, for a blob the link carries, to a peer a radio links). The ask
is then served as any fast-only one is, and the composite's raised-link wait carries the copy: no new hold, and never the
radio. A link only being attempted does not count (`bulkUnderWay` would admit it), so an ask from outside the window is
still refused, and the asymmetries this ADR accepted stay as they were.

## Amendment 2026-10-31 — a file no relay takes is marked "Not on relays", not "Nearby only"

Status: Accepted (2026-10-31), the maintainer's call during the #236 trial.

**Context:** a sent attachment no connected relay will take (`AttachmentRelay.TooLarge`, `Unsupported` or `Locked`, ADR
2026-10.8t2y) carried a "Nearby only" marker, and its dialog said the file "still arrives when you and %1$s are in Wi-Fi
or Bluetooth range". A DM file no relay takes is exactly the one a contact's direct link is offered for (L-7-7's `FILE`
row, `MeshManager.attachmentStuck`), so with links on both claims were wrong: the file could reach a contact across the
Internet after all.

**Decision:**

- The marker names what doesn't happen, not where the file can't go. It reads "Not on relays"
  (`chat_relay_not_relayed`, `AttachmentRelay.marksNotRelayed`), which is true in every build, links or not. The composer's
  staged caption drops its "Nearby only —" prefix and says the cause alone, reusing the dialog's titles.
- The dialog keeps its radio sentence and adds one line, `chat_relay_direct_link_note`, only where a link can come: a DM,
  this phone's switch on, and the peer's pinned profile carrying `CAP_INET_LINK` (`ChatUiState.relayDirectLinkNote`). The
  peer's own switch can't be seen from here, so the line says the link needs it on too. A group never says it: a link
  reaches one member, and group attachments raise no link demand.
- The marker goes once the DM peer proves it holds the file (ADR 2026-10.vy27's `attachment_holders`, any proving plane,
  read through `BlobRepository.observeHolders`): delivered, the file needs no relay. It does not break the marker's rule
  against appearing and quietly disappearing, which is about a relay retry: proof of delivery is permanent. A group file
  keeps its marker, since one member's proof says nothing of the others'.

**Consequences / limits:**

- The marker no longer tells a person without links that the file is radio-only; the dialog still says it arrives in
  range.
- A recipient who never answers the holder query leaves the marker standing even after delivery.
- Guarded by `ChatViewModelTest`'s `aDmFileOfOursLosesItsRelayMarkerOnceThePeerProvesItHoldsIt`,
  `aGroupFileKeepsItsRelayMarkerWhateverOneMemberHolds` and
  `theRelayMarkerNamesADirectLinkOnlyInADmWhosePeerTakesLinksWhileOurSwitchIsOn`, `ChatRelayIndicatorTest`'s
  `theMarkerNamesADirectLinkWhereOneCanCarryTheFile`, `RelayReachTest`'s marker case, and the `MessageBubbleNotRelayedLocked`
  and `MessageInputStagedLocked` screenshots.

## Amendment 2026-11-08: links ship in 2.11.0

2.11.0-beta.0 carried direct links through `gradle.properties`. The maintainer asked for them on in release builds for
good from 2.11.0, ahead of the rest of Phase 3, so `directLinks` now defaults to true in every build type in
`app/build.gradle.kts`, where F-Droid's -P-free rebuild reads it, and to false under `-Pslim=true`, whose phones have no
relay to cast a rendezvous through. Nothing else moves: `SettingsStore.directLinksEnabled` still defaults off, so a link
is offered or answered only once the person turns it on, and `-PdirectLinks=false` still wires nothing.

## Amendment 2026-11-20 — the push memo covers every plane

ADR 2026-11.bmks generalises the 2026-10-29 amendment's push memo to every plane and moves it into `CarryLedger`;
`LinkPushRounds` is deleted. A release is pending until a digest at least 5 s later (20 s when Bluetooth carried it)
judges it; one the digest lacks while we hold it is marked not kept for 10 minutes; a frame addressed to the peer is
never memoed. Only a proven link has a memo, and a contact's direct link always counts as proven. A direct-link digest
lists only the pair's view, so it feeds the ledger additively and never replaces a radio answer's digest. Its answer
keeps the view filter and gains the direct link's pace (256 KiB a second). The 2026-10-29 device trial's oracle (a link
that idles out because the memo holds the gap) still applies; `DirectLinkPushLabTest` keeps it.

## Amendment 2026-11-26 — a link's signal rides the pair's own radio link, and a link beside a radio rides any Wi-Fi

Status: Accepted (2026-11-26), the maintainer's call. GitLab #237, GitHub #66. Amends `docs/DIRECT_LINKS.md` L-1-3, L-2-2,
L-2-7, L-3-2, L-3-3, L-4-2 and L-7-11, and adds L-2-8 and L-4-4. Design-passed by the crypto and security reviewers (no
blocking finding). Built and checked on the JVM and in the lab (`LinkOverRadioLabTest`; `LinkSignalLaneTest`;
`MeshRouterTest.aLinkSignalByNoLaneIsDroppedBeforeItsIdIsMarkedSoTheHonestCopyStillLands`;
`InboundPipelineTest.aLinkSignalReachesTheLinkLayerFromASpoolOrItsAuthorsOwnProvenRadioLinkAlone`;
`MeshManagerTest.aLinkSignalWithNoSpoolRidesASealedRadioLinkToAPeerWhoseProfileTakesItAndNothingElse`;
`CompositeMeshTransportTest`'s sealed-radio case; `DirectLinksTest`'s L-4-4 cases; `LinkSessionTest`'s and
`PunchPolicyTest`'s no-route cases). Device trial passed 2026-12-03 (below).

Two contacts in Bluetooth range on one Wi-Fi, with relays off or a LAN whose uplink is down, never got the link that
would move their photos at LAN speed. Every attempt stopped at `NO_SIG`, since the signal rode spool sigs alone (this
ADR's 2026-10-28 amendment, and the receive rule in its 2026-10-27 seal amendment: "a signal only from a spool's cast").
Past that it would have stopped at `NO_PORT`, since a socket bound only to the validated default network. The
beside-a-radio amendment named the gap as a trap. The issue's reporter asked for a LAN plane; the maintainer narrowed it
to the offer.

- **The radio is a second lane, one hop only** (L-2-8). One seal goes on every lane that takes it, under one id: the pair's
  own sealed Bluetooth or Wi-Fi Aware link, point to point, and every spool's sig as before. The receiver keeps the first
  copy by id, and the radio's usually lands first. It is never flooded, relayed, handed on, custodied or fast-planed, and
  a multi-hop signal stays deferred. The link the radio picks is read off the child that sends it, sealed and so proven,
  never inferred from the peer's proof capability. The receiver's router takes a radio copy only from its author on a
  sealed link, `ttl = 0`, from a phone radio (`MeshTransport.phoneRadio`: Bluetooth or Wi-Fi Aware by kind, so a plane
  that keeps the default kind is never a lane by omission; the lab's radio says so explicitly). It asks this through one predicate (`LinkSignalLane`), the same one the
  pipeline's door asks, before the reopen guard, the meter and the seen mark, so a stray never spends the honest copy's
  id.
- **A capability bit gates the send** (`CAP_LINK_SIG_RADIO`, `0x800000`, renumbered from `0x400000` when it reached main, where `CAP_GROUP_WALKIE` held that bit; profile-only, beside `CAP_INET_LINK`). A
  released build marks a radio copy's id seen before its spool-only door drops it, which would cost the spool copy
  behind it and break links that work today.
- **Beside a radio, any Wi-Fi** (L-4-4; the maintainer's direction during the build, "irrespective of mobile data"). A
  link beside a radio is the one #236 makes only free, for attachments. It binds a Wi-Fi or Ethernet network the phone is
  on: the default or one beside mobile data, validated or not, never a VPN, Wi-Fi Aware or a captive portal, and none at
  all while the person's VPN is the default (the code review's blocking finding: a bypassable VPN would have let the
  socket leave outside the tunnel). The gate requests the Wi-Fi for every such socket's life
  (`AndroidInternetGate.leaseLan`): a Wi-Fi beside mobile data is a background network no app may bind, and a default one
  turns into one when mobile data takes over. That is the gate's one request, it makes nothing the default, a
  cancelled attempt leaves none behind, and a bind it refuses falls back to the default. A Wi-Fi with no
  validated route gives a port with no route: its own network's addresses alone, listed, targeted, learnt and followed;
  no STUN; no reflexive candidate; a temporary IPv6 address in place of the stable one. Metering is read off that Wi-Fi,
  as the lease was granted.
  A link with no radio beside it is unchanged.
- **The switch moves to Settings › Connections**, drawn whenever the build wires links. It no longer sits on the relays
  screen behind the relay switch. Its copy says a link works without relays, over the local network or the Internet.
  Someone who turned it on under the relay-scoped copy keeps it on without seeing the new copy. The audience is still
  accepted contacts, and the switch still defaults off.

**The costs and the traps:**

- **What the network operator sees.** On a hotel, campus or company Wi-Fi, whoever runs it sees the two phones' flow,
  which pairs two logins. The copy says so. The spool, for its part, sees no new signal.
- **A stray from a linked phone.** A phone with its own sealed link to this one can still send a `link` frame under an
  id it learnt. The router marks that id before the contact gate refuses the frame, and the honest copy under it is
  lost: one attempt, on this phone alone. This is the id-keyed seen set's open class, narrowed from every radio copy.
- **Picking the link.** A link replaced between the sender's pick and its send can carry the frame on a link the
  receiver refuses (`LINK_NOT_FROM_LINK`). The attempt waits out its answer and backs off. No id is burned, because the
  router drops the copy before the mark.
- **Crossing offers on unequal lanes.** If one end's offer rides the instant radio and the other's a spool lagging past
  `ANSWER_WAIT_MS`, the late offer reads as a link lost and can close the link the radio's offer just made (L-2-5). This
  needs a lane mismatch plus a relay lag over 15 s. It is owed a lab scenario, and has no fix until one shows it.
- **The background Wi-Fi.** That a `requestNetwork` for Wi-Fi with the Internet not required keeps an unvalidated Wi-Fi
  bindable beside mobile data is platform behaviour. The 2026-12-03 device trial checked it with mobile data on and
  off (below).
- **Two ends that read the radio differently.** As #236 accepted, an answerer that does not see the radio binds its
  default. A metered default makes that end decline with `m`.
- **The blob plane's fast route** (L-7-10) still reads the default network's metering. A receiver on mobile data beside
  an unmetered Wi-Fi waits for the tap on a download over its limit, though the link would be free. This is a follow-up.
- **The slim APK** still wires no links, though the radio now carries their offer. This is a follow-up decision.

**Device trial passed 2026-12-03, 13:46 to 14:52**, on the P7 and the P9, a direct Bluetooth link between them and Wi-Fi
Aware off on both, the P7 on no relay so the radio was the pair's only lane, and Google Fi LTE up on both. On the home
Wi-Fi, a manual offer each way came up by the radio lane in 1.0 and 2.1 s on `HOST`, and a declined control answered
`DECLINED` by the radio in 0.5 s. A 2 MB file raised a free link (`BULK`) that came up in 1.4 s and carried the file in
5.4 s, where the same file over Bluetooth was still crawling after 100 s. For the background Wi-Fi, the P7's Internet
was cut at the router, its LAN kept, and Android dropped the Wi-Fi's validation and made LTE the default, the Wi-Fi
staying connected. With mobile data on, an offer came up in 972 ms on `HOST` and a 2 MB file raised a link in 601 ms and
crossed it in 5.2 s. Mobile data off made the unvalidated Wi-Fi the default with a link up, which stayed up; an offer
then came up in 882 ms and a 2 MB file crossed a raised link in 4.4 s. Neither leg offered a reflexive candidate (no
STUN on a port with no route), and every lease the gate requested was released when its link closed. Notes in the lab's
`2026-12-03-lan-links/RESULTS.md`.

The trial found two faults, both fixed. `DirectLinks.bulkHeldBack` held back every `BULK` raise while a contact's
decline stood, and a decline stands until the contact offers or links itself, so a contact who switched links off and
back on kept getting large files over Bluetooth. A decline now holds back only a file no newer than it (L-2-6, L-7-11;
`fc23ba641`), and a rerun with that fix passed: three files declined one each, then a file sent after the switch came
back on rode a link up in 641 ms. The field log's `link_try` `net` read the phone's validated default rather than the
network the link's port is on, so it named the mobile data, or `OTHER`, for a link on the Wi-Fi; it now names the port's
network, as the signal does (`docs/FIELD_LOG.md`).
