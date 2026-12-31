# Architecture decision records

The load-bearing decisions and *why* they hold, so future work stays consistent. One
file each, in [`decisions/`](decisions/) — this page is the router. Open the file whose
row matches; don't guess from the title alone. Supersede by writing a new ADR and
changing the old one's `Status:` — never by deleting it.

**This file is generated. Do not edit it by hand.** Add a decision with
`python3 scripts/adr.py new "<title>" --topics a,b`, write the body, then
`python3 scripts/adr.py index`.

**Two id forms, and both are permanent.** ADRs `001`-`067` predate the split into
one-file-per-decision and keep their sequence numbers, because `ADR NNN` is cited ~815
times in code comments, `docs/` and commit messages — including commits F-Droid pins,
which cannot be rewritten. Everything since is `YYYY-MM.suffix` (`ADR 2026-08.k3f9`),
minted at random, because the sequence number was itself the merge conflict: parallel
worktrees all read the same "next number" and all took it. Cite whichever form an ADR
carries; never renumber an old one.

| ADR | Decision | Topics |
| --- | --- | --- |
| [001](decisions/001-di-is-koin.md) | DI is Koin, not Hilt | build, toolchain, di |
| [002](decisions/002-built-in-kotlin-is-overridden-to-2-4-0.md) | Built-in Kotlin is overridden to 2.4.0 (not AGP's bundled 2.2.10) | build, toolchain, kotlin |
| [003](decisions/003-two-radios-behind-one-meshtransport-seam.md) | Two radios behind one `MeshTransport` seam, no GMS/Nearby | mesh, architecture, radios |
| [004](decisions/004-two-plane-nan-design.md) | Two-plane NAN design (cue plane + ephemeral NDP) with an accept-any responder | mesh, nan, concurrency |
| [005](decisions/005-layered-opaque-cbor-wire-one-frame-signature.md) | Layered opaque-CBOR wire + one frame signature | wire, protocol, crypto |
| [006](decisions/006-convergent-custody-quota.md) | Convergent custody quota (frame-global `sentAt`, live-only, `ORIGIN_SELF` included) | custody, convergence, store-and-forward |
| [007](decisions/007-static-analysis-via-standalone-cli.md) | Static analysis via standalone CLI; Kover is the one plugin exception | build, toolchain, static-analysis |
| [008](decisions/008-db-v1-is-the-frozen-launch-baseline.md) | DB v1 is the frozen launch baseline — migrations mandatory from v1 | data, room, migrations |
| [009](decisions/009-one-shared-message-request-vs-accepted-predicate.md) | One shared "message request vs accepted" predicate (`Conversations.isAccepted`) | data, privacy, message-requests |
| [010](decisions/010-blocking-is-local-presentation-only.md) | Blocking is local presentation only — a blocked sender's broadcast/group message is still acked | privacy, custody, moderation |
| [011](decisions/011-static-analysis-room-schema-run-as-gradle-plugins.md) | Static analysis + Room schema run as Gradle plugins (supersedes 007) | build, toolchain, static-analysis |
| [012](decisions/012-r8-obfuscation.md) | R8 obfuscation (name mangling) enabled — the wire stays safe by construction | build, release, r8, wire |
| [013](decisions/013-accessibility-checks-run-via-compose-s-atf-integration.md) | Accessibility checks run via Compose's ATF integration, not Espresso | testing, a11y |
| [014](decisions/014-f-droid-ships-our-signed-apk.md) | F-Droid ships *our* signed APK (reproducible `Binaries:`), not an F-Droid-signed rebuild | release, fdroid, reproducible-builds |
| [015](decisions/015-qr-scanning-is-camerax-zxing-core.md) | QR scanning is CameraX + zxing core, not zxing-android-embedded | ui, contacts, camera |
| [016](decisions/016-dm-forward-secrecy-is-an-epoch-rekey-ratchet.md) | DM forward secrecy is an epoch-rekey ratchet (not Double Ratchet, not libsignal) | crypto, pfs, dm |
| [017](decisions/017-group-forward-secrecy-is-a-sender-key-ratchet-over-the-pairwise-dm-sessions.md) | Group forward secrecy is a sender-key ratchet over the pairwise DM sessions (not pairwise fan-out, not MLS-lite) | crypto, pfs, groups |
| [018](decisions/018-receipts-and-reactions-are-sealed-as-v2-ctl-frames.md) | Receipts and reactions are sealed as v2 ctl frames; the DM vaccine-purge is retired for the sealed era | crypto, wire, receipts |
| [019](decisions/019-the-internet-plane-is-a-scoped-custody-spool-protocol.md) | The internet plane is a scoped-custody spool protocol — M1 ships the public spec plus pure-crypto anchors, nothing else | spool, crypto, protocol |
| [020](decisions/020-profile-updates-are-sealed-as-a-v2-ctl.md) | Profile updates are sealed as a v2 ctl; the cleartext profile frame keeps first contact | crypto, wire, profile |
| [021](decisions/021-attachment-uploads-are-deferred-while-the-radios-still-carry-them.md) | Attachment uploads are deferred while the radios still carry them; the frame plane stays unconditional | spool, attachments |
| [022](decisions/022-the-cleartext-profile-frame-rides-the-spool-plane.md) | The cleartext profile frame rides the spool plane, and its version leaves `sentAt` | spool, profile, wire |
| [023](decisions/023-a-split-brain-ratchet-root-requests-a-reset.md) | A split-brain ratchet root requests a reset, like every other unreadable v2 DM | crypto, pfs, recovery |
| [024](decisions/024-the-reset-heuristic-only-counts-frames-from-the-era-it-would-abandon.md) | The reset heuristic only counts frames from the era it would abandon; an explicit reset is never a race remnant | crypto, pfs, recovery |
| [025](decisions/025-a-spool-s-advertised-limits-are-a-claim.md) | A spool's advertised limits are a claim, not a bound — the client's own request is the bound | spool, limits |
| [026](decisions/026-the-era-gate-is-single-clock-only-when-we-responded.md) | The era gate is single-clock only when we responded; the initiator half needs a local bound | crypto, pfs, recovery |
| [027](decisions/027-local-epoch-retention-orders-by-mint-time.md) | Local-epoch retention orders by mint time; a re-minted epoch number replaces the dead era's key | crypto, pfs, retention |
| [028](decisions/028-crash-reports-are-captured-on-device.md) | Crash reports are captured on-device, redacted in two phases, and handed over only by the user | privacy, crash-reports, support |
| [029](decisions/029-taking-a-photo-in-a-chat-is-an-in-app-camerax-surface.md) | Taking a photo in a chat is an in-app CameraX surface, entered by long-press, ingested in memory | ui, attachments, camera |
| [030](decisions/030-coordination-plane-compaction-is-transport-local.md) | Coordination-plane compaction is transport-local: compact framing + preset-dict deflate + ≤3-part fragmentation, capability-gated per peer | wire, mesh, compaction |
| [031](decisions/031-the-internet-relay-plane-ships-dark-behind-buildconfig-internet-plane.md) | The Internet-relay plane ships dark behind `BuildConfig.INTERNET_PLANE`, gated at `spoolEnabled` — not stripped | spool, release, flags |
| [032](decisions/032-the-scope-table-is-gated-on-a-confirmed-session.md) | The scope table is gated on a confirmed session, never on the Message Requests rule | spool, privacy, message-requests |
| [033](decisions/033-group-delivery-ticks-escalate-into-custody-when-the-author-is-absent.md) | Group delivery ticks escalate into custody when the author is absent, batched as one sealed ctl frame | custody, groups, receipts |
| [034](decisions/034-a-voice-note-is-an-ordinary-attachment-with-an-audio-mime.md) | A voice note is an ordinary attachment with an audio MIME | attachments, ui, audio |
| [035](decisions/035-an-attachment-s-mime-type-leaves-the-cleartext-frame.md) | An attachment's MIME type leaves the cleartext frame | attachments, wire, privacy |
| [036](decisions/036-per-member-group-delivery-is-a-local-acker-table.md) | Per-member group delivery is a local acker table; the tick's wire semantic is untouched | groups, data, receipts |
| [037](decisions/037-a-bundled-model-that-crashes-the-process-natively-is-latched-off.md) | A bundled model that crashes the process natively is latched off, on evidence rather than on failure | moderation, reliability, ml |
| [038](decisions/038-lora-range-extension-is-a-fast-plane-only-meshtransport-child-over-a-meshtastic.md) | LoRa range extension is a fast-plane-only `MeshTransport` child over a Meshtastic board (BLE GATT) | lora, mesh, architecture |
| [039](decisions/039-sealed-dms-ride-the-lora-plane-through-a-long-range-fan-out-seam.md) | Sealed DMs ride the LoRa plane through a long-range fan-out seam, re-offered on first hearing | lora, crypto, dm |
| [040](decisions/040-the-lora-plane-gets-a-face.md) | The LoRa plane gets a face: an arrival plane per message, a header glyph, a board-only picker | lora, ui |
| [041](decisions/041-the-board-s-battery-is-read-off-the-handshake-and-its-per-minute-telemetry.md) | The board's battery is read off the handshake and its per-minute telemetry, never polled | lora, telemetry |
| [042](decisions/042-contacts-at-a-distance.md) | Contacts at a distance: a signed contact card, the `CTL_PROFILE` intro, and an identity-derived pair scope | contacts, crypto, spool |
| [043](decisions/043-a-refused-foreground-start-retires-the-service-instead-of-crashing.md) | A refused foreground start retires the service instead of crashing, and the wedge cure asks first | reliability, service, android |
| [044](decisions/044-pockets-bridge-over-lora.md) | Pockets bridge over LoRa: an elected gateway, an airtime budget, and a gossiped custody window | lora, custody, airtime |
| [045](decisions/045-board-setup-is-one-step-that-stays-on-the-public-frequency.md) | Board setup is one step that stays on the public frequency, quiets the board, and stops it repeating | lora, ui, provisioning |
| [046](decisions/046-arrival-time-is-our-own-clock.md) | Arrival time is our own clock, stamped once inbound, and never backfilled | data, room, ui |
| [047](decisions/047-motion-is-a-vocabulary-in-one-file.md) | Motion is a vocabulary in one file, gated on the platform's own reduce-motion setting | ui, a11y, motion |
| [048](decisions/048-the-baseline-profile-is-a-committed-text-file.md) | The baseline profile is a committed text file; everything that produces it is quarantined behind a flag | build, release, perf |
| [049](decisions/049-a-board-set-up-for-knit-is-renamed-for-knit.md) | A board set up for Knit is renamed for Knit, from its own node number, and named back on restore | lora, provisioning |
| [050](decisions/050-the-broad-library-keeps-are-gone.md) | The broad library keeps are gone: R8 now optimizes 97% of the app, and the xmlpull duplication bites twice | build, release, r8, perf |
| [051](decisions/051-play-named-tink.md) | Play named Tink; the unbounded decode was ours, in the notifier, on peer-supplied bytes | security, release, images |
| [052](decisions/052-a-wi-fi-aware-attach-that-keeps-failing-is-a-binder-leak.md) | A Wi-Fi Aware attach that keeps failing is a binder leak, so the retry budget is a leak budget | mesh, nan, reliability |
| [053](decisions/053-the-sealed-delivery-tick-retries-on-a-backoff.md) | The sealed delivery tick retries on a backoff, because its retry cadence outran the dedup window | crypto, custody, receipts |
| [054](decisions/054-casual-texting-must-not-black-out-the-lora-plane.md) | Casual texting must not black out the LoRa plane: a recipient gate, a 15-minute window, and coalesced receipts | lora, custody, airtime |
| [055](decisions/055-the-attach-budget-s-refund-path-was-the-leak.md) | The attach budget's refund path was the leak: a bound is only worth what refunds it | mesh, nan, reliability |
| [056](decisions/056-the-key-bootstrap-gets-a-share-of-the-window.md) | The key bootstrap gets a share of the window, not an exemption from it | lora, crypto, airtime |
| [057](decisions/057-a-profile-is-fanned-once-per-publish.md) | A profile is fanned once per publish, and a lost one is repaired by the digest, not by repetition | profile, mesh, convergence |
| [058](decisions/058-a-name-is-a-label.md) | A name is a label; the alias is its discriminator | ui, contacts, identity |
| [059](decisions/059-crypto-scheme-v3.md) | Crypto scheme v3: the nonce is derived, the plaintext is compact, and the live-link tick is unsigned | crypto, wire, compaction |
| [060](decisions/060-the-fast-planes-carry-a-transcoding-of-the-signed-bytes.md) | The fast planes carry a transcoding of the signed bytes, rebuilt and verified at the receiver | wire, mesh, compaction |
| [061](decisions/061-a-coordination-plane-frame-is-a-sighting-of-the-hop-that-delivered-it.md) | A coordination-plane frame is a sighting of the hop that delivered it, never of its author | mesh, wire, presence |
| [062](decisions/062-a-spool-blob-our-custody-will-never-hold-is-accounted.md) | A spool blob our custody will never hold is accounted, not re-pulled | spool, custody, accounting |
| [063](decisions/063-a-relay-list-needs-two-verbs.md) | A relay list needs two verbs: the plane's switch says whether, each relay's says which | spool, ui, relays |
| [064](decisions/064-the-internet-plane-is-introduced-at-2-4-0.md) | The Internet plane is introduced at 2.4.0: the switch that hid it becomes the user's own | spool, release, ui |
| [065](decisions/065-room-3-arrives-as-a-package-move.md) | Room 3 arrives as a package move, and takes SQLCipher's driver with it | data, room, build |
| [066](decisions/066-a-status-notice-is-derived.md) | A status notice is derived, never carried — and it is furniture, not a message | ui, data, wire |
| [067](decisions/067-a-dedicated-lora-frequency-is-a-debug-only-second-bargain.md) | A dedicated LoRa frequency is a debug-only second bargain, and it is the *politeness* ceiling it lifts | lora, airtime, debug |
| [2026-09.26q3](decisions/2026-09-26q3-the-meshtastic-room-is-a-local-mirror-of-the-bound-board-s-slot-0.md) | The Meshtastic room is a local mirror of the bound board's slot 0 | lora, meshtastic, mesh |
| [2026-09.29dw](decisions/2026-09-29dw-the-boot-receiver-s-mesh-start-skips-the-process-state-pre-check.md) | The boot receiver's mesh start skips the process-state pre-check | reliability, service, android |
| [2026-09.2ajk](decisions/2026-09-2ajk-lora-reach-is-relay-reach.md) | LoRa reach is relay reach, and a custody re-serve is not presence | lora, mesh, ui |
| [2026-09.2v2t](decisions/2026-09-2v2t-a-phone-s-mesh-contribution-is-counted-at-the-hand-off.md) | A phone's mesh contribution is counted at the hand-off, once per message, and stays on the phone | ui, custody, privacy |
| [2026-09.37ce](decisions/2026-09-37ce-a-direct-transfer-s-bytes-are-sealed.md) | A direct transfer's bytes are sealed, not just sent over WPA2 | transfer, crypto |
| [2026-09.3yje](decisions/2026-09-3yje-the-open-to-chat-cue-introduces-strangers-only.md) | The open-to-chat cue introduces strangers only, gated on a two-way exchange | notifications, presence, data |
| [2026-09.4n5p](decisions/2026-09-4n5p-a-knit-board-answers-a-meshtastic-dm-once.md) | A Knit board answers a Meshtastic DM once | lora, meshtastic, provisioning |
| [2026-09.4tx5](decisions/2026-09-4tx5-a-blob-is-served-only-to-a-fresh-ask.md) | A blob is served only to a fresh ask, and never asked for while it is arriving | mesh, attachments, blob-exchange, bluetooth |
| [2026-09.535d](decisions/2026-09-535d-the-mesh-service-asks-for-the-location-foreground-type-on-the-location-tiers.md) | The mesh service asks for the location foreground type on the location tiers | reliability, service, android, permissions |
| [2026-09.54xg](decisions/2026-09-54xg-the-unused-app-switch-is-shown-where-the-battery-exemption-is.md) | The unused-app switch is shown where the battery exemption is | ui, onboarding, settings, permissions |
| [2026-09.5bqu](decisions/2026-09-5bqu-the-lora-plane-is-fully-quiescent-until-a-board-is-configured.md) | The LoRa plane is fully quiescent until a board is configured | lora, mesh, performance |
| [2026-09.5dt2](decisions/2026-09-5dt2-a-queued-lora-frame-is-re-asked-the-gates-it-passed-at-enqueue.md) | A queued LoRa frame is re-asked the gates it passed at enqueue | lora, airtime |
| [2026-09.66cw](decisions/2026-09-66cw-a-spool-bearer-token-is-stored-in-the-clear.md) | A spool bearer token is stored in the clear, and one canonical URL is what gets stored | spool, privacy, settings, data |
| [2026-09.6eb6](decisions/2026-09-6eb6-in-app-about-and-licenses.md) | In-app About and licenses: a hand-kept list pinned to the notices file and the release classpath | ui, build, release, settings |
| [2026-09.6gk8](decisions/2026-09-6gk8-a-co-pocket-board-s-airing-is-not-lora-reach.md) | A co-pocket board's airing is not LoRa reach, and a cleartext tick backs off | lora, acksync, receipts, airtime |
| [2026-09.6gtm](decisions/2026-09-6gtm-the-lora-plane-is-introduced-at-2-5-0.md) | The LoRa plane is introduced at 2.5.0 | lora, release, mesh |
| [2026-09.6mj7](decisions/2026-09-6mj7-a-backup-is-one-sealed-file-under-a-recovery-key.md) | A backup is one sealed file under a recovery key, and a restore is a move | data, crypto, ui, backup |
| [2026-09.6nmy](decisions/2026-09-6nmy-a-frame-crosses-a-bluetooth-link-at-most-once.md) | A frame crosses a Bluetooth link at most once | bluetooth, fast-path, battery |
| [2026-09.6st4](decisions/2026-09-6st4-the-heal-basket-runs-what-is-due.md) | The heal basket runs what is due | mesh, battery |
| [2026-09.6ww7](decisions/2026-09-6ww7-a-group-chat-says-lora-will-not-carry-it.md) | A group chat says LoRa will not carry it | lora, ui |
| [2026-09.7463](decisions/2026-09-7463-sealed-dm-form-chat-rides-the-targeted-coordination-plane-arm.md) | Sealed DM-form chat rides the targeted coordination-plane arm | mesh, nan, fanout |
| [2026-09.74fq](decisions/2026-09-74fq-open-to-chat-is-a-carried-profile-flag.md) | Open to chat is a carried profile flag, and the nearby cue is batched with per-person and hourly cooldowns | profile, wire, notifications, ui |
| [2026-09.7ad3](decisions/2026-09-7ad3-a-saved-file-opens-in-the-app-that-claims-its-type.md) | A saved file opens in the app that claims its type, and a second tap opens that copy | attachments, ui |
| [2026-09.7bu7](decisions/2026-09-7bu7-a-profile-is-custodied-wherever-it-is-delivered.md) | A profile is custodied wherever it is delivered, flooded or served | mesh, custody, profile, convergence |
| [2026-09.7c8n](decisions/2026-09-7c8n-gossip-pays-for-its-own-air.md) | Gossip pays for its own air, and a backfill round skips what it cannot afford | lora, airtime, reliability |
| [2026-09.7r4d](decisions/2026-09-7r4d-a-post-typed-in-the-bridged-room-is-the-same-frame-with-no-speaker.md) | A post typed in the bridged room is the same frame with no speaker | lora, meshtastic, mesh |
| [2026-09.7svb](decisions/2026-09-7svb-a-lora-rate-limiter-that-resets-on-launch-is-not-a-rate-limiter.md) | A LoRa rate limiter that resets on launch is not a rate limiter | lora, airtime, reliability |
| [2026-09.7uqe](decisions/2026-09-7uqe-a-file-offer-is-an-event-of-its-own.md) | A file offer is an event of its own, not a line in the chat | transfer, ui, notifications |
| [2026-09.7x8k](decisions/2026-09-7x8k-a-send-waits-for-the-card-its-link-is-fetching.md) | A send waits for the card its link is fetching, and a LoRa thread takes one like a photo | attachments, ui, network |
| [2026-09.9469](decisions/2026-09-9469-a-post-to-the-meshtastic-room-carries-no-author-name.md) | A post to the Meshtastic room carries no author name | lora, meshtastic, privacy |
| [2026-09.995c](decisions/2026-09-995c-a-peer-rename-notice-stores-both-names.md) | A peer rename notice stores both names | ui, data |
| [2026-09.9dnk](decisions/2026-09-9dnk-the-wedge-watchdog-s-tier-1-responder-refresh-is-capped-per-episode.md) | The wedge watchdog's Tier-1 responder refresh is capped per episode | mesh, nan, recovery |
| [2026-09.9xuu](decisions/2026-09-9xuu-a-stranger-s-backlog-converges-when-the-key-lands.md) | A stranger's backlog converges when the key lands | custody, mesh, convergence |
| [2026-09.a8ud](decisions/2026-09-a8ud-supervised-and-managed-phones-are-named.md) | Supervised and managed phones are named, and a blocked grant points at whoever holds it | ui, onboarding, permissions, reliability |
| [2026-09.aa27](decisions/2026-09-aa27-a-room-delivery-tick-rides-a-frame-already-going-to-its-author.md) | A room delivery tick rides a frame already going to its author | receipts, mesh, lora |
| [2026-09.adgd](decisions/2026-09-adgd-removing-a-contact-undoes-our-own-signals-and-tells-no-one.md) | Removing a contact undoes our own signals and tells no one | contacts, privacy, ui, commons |
| [2026-09.adpz](decisions/2026-09-adpz-a-receipt-that-lands-before-its-dm-vaccinates-the-dm-on-arrival.md) | A receipt that lands before its DM vaccinates the DM on arrival | mesh, custody, receipts, convergence |
| [2026-09.amzn](decisions/2026-09-amzn-a-spool-s-answers-are-bounded-by-what-the-client-can-track.md) | A spool's answers are bounded by what the client can track | spool, hardening |
| [2026-09.bgk3](decisions/2026-09-bgk3-an-unfulfillable-responder-request-is-re-filed-on-a-curve-and-given-up-on.md) | An unfulfillable responder request is re-filed on a curve and given up on | wifi-aware, reliability, mesh |
| [2026-09.bts9](decisions/2026-09-bts9-the-block-list-never-enters-custody.md) | The block list never enters custody: a blocker carries a blocked sender's frames like every other node | custody, convergence, moderation, privacy |
| [2026-09.cf7a](decisions/2026-09-cf7a-a-meshtastic-public-post-is-a-signed-attribution-in-its-own-room.md) | A Meshtastic public post is a signed attribution in its own room | lora, meshtastic, mesh |
| [2026-09.cq9z](decisions/2026-09-cq9z-bundled-models-are-leased.md) | Bundled models are leased, not held resident | moderation, ml, battery, reliability |
| [2026-09.dcah](decisions/2026-09-dcah-the-scope-table-derives-on-its-inputs-events.md) | The scope table derives on its inputs' events | spool, battery |
| [2026-09.dqvb](decisions/2026-09-dqvb-an-android-phone-rings-the-doorbell-of-a-peer-whose-hello-asks-for-it.md) | An Android phone rings the doorbell of a peer whose HELLO asks for it | ble, transport, interop, wire |
| [2026-09.e8yw](decisions/2026-09-e8yw-the-bytes-own-radio-arrival-is-the-recipient-s-deferral-evidence.md) | The bytes' own radio arrival is the recipient's deferral evidence, noted before they are stored | spool, attachments |
| [2026-09.emd7](decisions/2026-09-emd7-a-knit-board-tells-the-mesh-it-is-unmonitored.md) | A Knit board tells the mesh it is unmonitored | lora, meshtastic, provisioning |
| [2026-09.f69x](decisions/2026-09-f69x-a-start-into-a-demoted-foreground-service-re-claims-the-state-instead-of-timing.md) | A start into a demoted foreground service re-claims the state instead of timing out | reliability, service, android |
| [2026-09.fjcw](decisions/2026-09-fjcw-the-chat-reads-blob-sizes-for-its-window.md) | The chat reads blob sizes for its window, not the table | chat, blobs, battery |
| [2026-09.fq6b](decisions/2026-09-fq6b-overscroll-and-ripple-take-their-colour-from-the-theme.md) | Overscroll and ripple take their colour from the theme | ui, theme |
| [2026-09.fzh7](decisions/2026-09-fzh7-wire-vectors-live-in-vectors-as-json-that-every-port-tests-against.md) | wire vectors live in vectors/ as JSON that every port tests against | wire, testing, ios |
| [2026-09.g64k](decisions/2026-09-g64k-a-carrier-keeps-the-signed-profile-of-everyone-it-carries.md) | A carrier keeps the signed profile of everyone it carries | custody, mesh, convergence, keys |
| [2026-09.gc3m](decisions/2026-09-gc3m-battery-use-set-to-restricted-is-its-own-state.md) | Battery use set to Restricted is its own state, shown where the exemption is | ui, onboarding, settings, reliability |
| [2026-09.gdhp](decisions/2026-09-gdhp-every-sender-supplied-last-writer-wins-clock-is-clamped-to-the-skew-window.md) | Every sender-supplied last-writer-wins clock is clamped to the skew window | mesh, groups, profile, reactions |
| [2026-09.ggq4](decisions/2026-09-ggq4-a-heard-meshtastic-post-is-verified-against-the-board-key-in-its-author-s-profil.md) | A heard Meshtastic post is verified against the board key in its author's profile | lora, meshtastic, mesh |
| [2026-09.hd5n](decisions/2026-09-hd5n-the-chat-thread-reads-a-newest-anchored-window.md) | The chat thread reads a newest-anchored window, not the whole conversation | ui, data, perf |
| [2026-09.hj4a](decisions/2026-09-hj4a-a-lonely-bluetooth-node-dials-a-larger-peer-it-sights.md) | A lonely Bluetooth node dials a larger peer it sights | ble, transport, interop |
| [2026-09.hknx](decisions/2026-09-hknx-the-two-profile-screens-share-a-section-vocabulary.md) | The two profile screens share a section vocabulary, and Save moves to the app bar | ui, profile |
| [2026-09.hp88](decisions/2026-09-hp88-an-absent-meshtastic-board-is-awaited-by-the-controller.md) | An absent Meshtastic board is awaited by the controller, not dialled | lora, ble, power |
| [2026-09.j8c7](decisions/2026-09-j8c7-a-photo-less-avatar-wears-its-node-id-s-hue.md) | A photo-less avatar wears its node id's hue, in a fixed palette shared with the notification shade | ui, identity, notifications |
| [2026-09.jjhg](decisions/2026-09-jjhg-a-starved-coordination-plane-is-cured-by-a-nan-restart.md) | A starved coordination plane is cured by a NAN restart, and the watchdog reads acks to know | mesh, nan, recovery |
| [2026-09.k68y](decisions/2026-09-k68y-diagnostics-reads-a-relay-s-build-from-its-source-offer.md) | Diagnostics reads a relay's build from its /source offer, not from HELLO | spool, diagnostics, ui |
| [2026-09.kb68](decisions/2026-09-kb68-a-lonely-node-relaxes-its-discovery-cadence.md) | A lonely node relaxes its discovery cadence | wifi-aware, battery, reliability |
| [2026-09.kwq2](decisions/2026-09-kwq2-an-android-phone-finds-an-iphone-through-its-gatt-payload-and-dials-it.md) | An Android phone finds an iPhone through its GATT payload and dials it | ble, transport, interop |
| [2026-09.m7vn](decisions/2026-09-m7vn-settings-and-your-profile-are-two-screens.md) | Settings and your profile are two screens | ui, navigation, settings, profile |
| [2026-09.m8kc](decisions/2026-09-m8kc-an-initiate-that-costs-the-phone-its-wi-fi-is-given-up-on.md) | An initiate that costs the phone its Wi-Fi is given up on | wifi-aware, reliability, mesh |
| [2026-09.m9h8](decisions/2026-09-m9h8-material-you-is-opt-in.md) | Material You is opt-in, and green stays green | ui, theme, settings |
| [2026-09.mhs5](decisions/2026-09-mhs5-a-lora-packet-is-padded-past-the-firmware-s-signature-cliff.md) | A LoRa packet is padded past the firmware's signature cliff | lora, airtime, link |
| [2026-09.mjaj](decisions/2026-09-mjaj-the-group-seed-carries-the-founding-roster.md) | The group seed carries the founding roster | groups, roster, spool, wire |
| [2026-09.n752](decisions/2026-09-n752-a-link-preview-is-a-sender-fetched-card-riding-the-photo-path.md) | A link preview is a sender-fetched card riding the photo path | attachments, ui, wire, privacy, moderation, network |
| [2026-09.nxcq](decisions/2026-09-nxcq-a-group-s-decided-photo-is-stored-at-once-and-the-shown-photo-waits-for-its-byte.md) | A group's decided photo is stored at once and the shown photo waits for its bytes | groups, mesh, convergence |
| [2026-09.nzpr](decisions/2026-09-nzpr-onboarding-gates-on-the-radio-permissions-only.md) | Onboarding gates on the radio permissions only | ui, onboarding, permissions |
| [2026-09.p7j8](decisions/2026-09-p7j8-a-missing-ack-is-not-evidence-until-an-ack-could-have-arrived.md) | A missing ack is not evidence until an ack could have arrived, and it is read from both ends of the DM | spool, attachments |
| [2026-09.ptv8](decisions/2026-09-ptv8-a-missing-attachment-is-re-wanted-from-the-database-at-every-link-up.md) | A missing attachment is re-wanted from the database at every link-up, not only at startup | mesh, attachments, blob-exchange, lora |
| [2026-09.pz9g](decisions/2026-09-pz9g-a-frame-moves-a-session-s-era-only-when-it-derives-a-fresh-epoch-under-the-activ.md) | A frame moves a session's era only when it derives a fresh epoch under the active root | crypto, pfs, recovery |
| [2026-09.qerd](decisions/2026-09-qerd-a-session-reset-the-peer-would-refuse-is-never-sent.md) | A session reset the peer would refuse is never sent | crypto, pfs, recovery, backup |
| [2026-09.qgk4](decisions/2026-09-qgk4-the-startup-profile-ships-beside-the-baseline-one.md) | The startup profile ships beside the baseline one, from the same journey | performance, build, distribution |
| [2026-09.qq2r](decisions/2026-09-qq2r-a-file-is-an-ordinary-attachment-with-an-arbitrary-mime-and-a-sealed-name.md) | A file is an ordinary attachment with an arbitrary MIME and a sealed name | attachments, ui, wire, moderation |
| [2026-09.qsj6](decisions/2026-09-qsj6-a-heard-inconsistent-offer-is-news.md) | A heard inconsistent OFFER is news | lora, airtime, reliability |
| [2026-09.qtg9](decisions/2026-09-qtg9-an-unsent-draft-is-a-row-in-the-encrypted-database.md) | An unsent draft is a row in the encrypted database, handed to the composer once | ui, data, room, privacy |
| [2026-09.qztx](decisions/2026-09-qztx-a-publish-stamp-is-signed-once.md) | A publish stamp is signed once, under one lock, by whoever writes it | mesh, spool, profiles |
| [2026-09.rre4](decisions/2026-09-rre4-the-lora-backfill-serves-the-room-before-dms.md) | The LoRa backfill serves the room before DMs | lora, airtime, custody |
| [2026-09.shzv](decisions/2026-09-shzv-the-bluetooth-responder-admits-a-dialer-it-never-sighted.md) | The Bluetooth responder admits a dialer it never sighted | ble, transport, interop |
| [2026-09.sjaa](decisions/2026-09-sjaa-ble-side-channel.md) | BLE side channel: small floodable frames ride non-connectable extended-advertising pages | mesh, bluetooth |
| [2026-09.sre4](decisions/2026-09-sre4-a-resolved-meshtastic-author-s-avatar-opens-the-caveat.md) | A resolved Meshtastic author's avatar opens the caveat, not the profile | lora, meshtastic, ui |
| [2026-09.t8t8](decisions/2026-09-t8t8-an-offer-is-not-backfill-and-must-not-compete-with-it.md) | An OFFER is not backfill and must not compete with it | lora, airtime, reliability |
| [2026-09.tjfb](decisions/2026-09-tjfb-a-link-holds-at-most-one-custody-digest-waiting-to-be-written.md) | A link holds at most one custody digest waiting to be written | mesh, custody, airtime |
| [2026-09.tmbq](decisions/2026-09-tmbq-a-relay-invite-is-a-bearer-link.md) | A relay invite is a bearer link, applied on consent and never silently | spool, relays, ui, contacts |
| [2026-09.tss4](decisions/2026-09-tss4-a-shared-location-is-a-geo-uri-in-the-body.md) | A shared location is a geo URI in the body, read only when you send it | location, privacy, ui, permissions, moderation |
| [2026-09.u8qj](decisions/2026-09-u8qj-the-ble-side-scan-is-off-while-every-capable-peer-is-linked-and-nothing-streams.md) | The BLE side scan is off while every capable peer is linked and nothing streams | mesh, bluetooth |
| [2026-09.uc8p](decisions/2026-09-uc8p-a-profile-is-re-flooded-to-a-peer-once-per-seen-window.md) | A profile is re-flooded to a peer once per seen window | mesh, battery |
| [2026-09.un9n](decisions/2026-09-un9n-a-never-drawn-window-is-recovered-by-recreating-it.md) | A never-drawn window is recovered by recreating it | ui, android, resilience, back |
| [2026-09.ursc](decisions/2026-09-ursc-the-nearby-room-says-when-lora-airtime-is-spent.md) | The Nearby room says when LoRa airtime is spent | lora, ui |
| [2026-09.uzkm](decisions/2026-09-uzkm-sqlcipher-is-keyed-with-the-raw-key.md) | SQLCipher is keyed with the raw key, and its pool holds four connections | data, crypto, performance, backup |
| [2026-09.v5ck](decisions/2026-09-v5ck-light-and-dark-are-a-per-app-night-mode.md) | Light and dark are a per-app night mode | ui, theme, settings |
| [2026-09.v66c](decisions/2026-09-v66c-reactions-are-an-open-emoji-set-with-a-receive-side-length-cap.md) | Reactions are an open emoji set with a receive-side length cap | wire, ui, limits |
| [2026-09.v6fu](decisions/2026-09-v6fu-a-founding-member-who-left-rejoins-by-their-own-signed-frame.md) | A founding member who left rejoins by their own signed frame | groups, roster, crypto |
| [2026-09.vej5](decisions/2026-09-vej5-a-spool-is-connected-once-it-says-hello.md) | A spool is connected once it says hello, and a route that swallows the socket is unreachable | spool, ui, diagnostics |
| [2026-09.vybk](decisions/2026-09-vybk-a-room-flood-is-bounded-by-the-link-it-came-over-and-displaces-strangers-before.md) | A room flood is bounded by the link it came over and displaces strangers before contacts | mesh, retention, sybil |
| [2026-09.vztn](decisions/2026-09-vztn-the-mesh-graph-is-built-off-the-main-thread.md) | The mesh graph is built off the main thread; the service only starts it there | reliability, service, android |
| [2026-09.w3xk](decisions/2026-09-w3xk-a-screen-on-lonely-node-relaxes-its-bluetooth-scan-after-three-minutes.md) | A screen-on lonely node relaxes its Bluetooth scan after three minutes | bluetooth, battery |
| [2026-09.wa79](decisions/2026-09-wa79-a-scope-heals-when-something-changed.md) | A scope heals when something changed | spool, battery, reliability |
| [2026-09.wdfz](decisions/2026-09-wdfz-message-search-is-an-external-content-fts4-index-over-messages-body.md) | Message search is an external-content FTS4 index over messages.body | data, room, search, perf |
| [2026-09.wetm](decisions/2026-09-wetm-a-bonded-watch-reads-the-mesh-status-from-a-read-only-gatt-characteristic.md) | A bonded watch reads the mesh status from a read-only GATT characteristic | wear, ble, privacy |
| [2026-09.wkbk](decisions/2026-09-wkbk-a-gateway-hands-a-targeted-tick-the-last-hop.md) | A gateway hands a targeted tick the last hop | receipts, mesh, lora |
| [2026-09.wnh6](decisions/2026-09-wnh6-search-is-one-screen-over-the-chat-list-s-own-universe.md) | Search is one screen over the chat list's own universe, and a hit opens the thread on one message | ui, search, navigation |
| [2026-09.wtmz](decisions/2026-09-wtmz-a-large-file-goes-off-the-mesh.md) | A large file goes off the mesh, over a Wi-Fi group the two phones raise | transfer, mesh, wifi |
| [2026-09.wuqj](decisions/2026-09-wuqj-an-alias-is-a-word-encoded-digest-prefix-that-grows-when-matched.md) | An alias is a word-encoded digest prefix that grows when matched | identity, ui, security |
| [2026-09.wx8e](decisions/2026-09-wx8e-the-commons-is-a-private-spool-s-group-chat.md) | The commons is a private spool's group chat | spool, commons |
| [2026-09.wz99](decisions/2026-09-wz99-the-mesh-pauses-in-place-for-a-fixed-span-and-resumes-itself-from-an-inexact-ala.md) | The mesh pauses in place for a fixed span and resumes itself from an inexact alarm | service, android, ui, settings |
| [2026-09.x52a](decisions/2026-09-x52a-the-meshtastic-room-is-a-switch.md) | The Meshtastic room is a switch, and off means unread | lora, ui, settings |
| [2026-09.xdm2](decisions/2026-09-xdm2-a-queued-snapshot-is-replaced-by-its-own-newer-copy.md) | A queued snapshot is replaced by its own newer copy | lora, airtime, mesh |
| [2026-09.xmte](decisions/2026-09-xmte-radio-evidence-for-an-attachment-deferral-must-name-a-short-range-plane.md) | Radio evidence for an attachment deferral must name a short-range plane | spool, attachments, receipts |
| [2026-09.y5f3](decisions/2026-09-y5f3-a-ride-hold-has-a-deadline.md) | A ride hold has a deadline, and the spool is the room tick's first way home | receipts, mesh, lora, spool |
| [2026-09.y8pu](decisions/2026-09-y8pu-a-lora-fan-out-nobody-heard-does-not-suppress-its-own-backfill.md) | A LoRa fan-out nobody heard does not suppress its own backfill | lora, custody, reliability |
| [2026-09.ypcc](decisions/2026-09-ypcc-a-cloned-identity-is-detected-from-its-own-profile-stamp.md) | A cloned identity is detected from its own profile stamp, and sign-out is a wipe | mesh, ui, backup |
| [2026-09.ywzn](decisions/2026-09-ywzn-a-blob-obtained-off-the-radios-serves-the-neighbours-that-asked-for-it.md) | A blob obtained off the radios serves the neighbours that asked for it | mesh, attachments, spool |
| [2026-09.z58t](decisions/2026-09-z58t-the-chat-list-reads-per-thread-summaries.md) | The chat list reads per-thread summaries, and an accepted thread has no retention cap | data, ui, perf |
| [2026-09.zapp](decisions/2026-09-zapp-a-photo-less-group-avatar-is-its-members-faces.md) | A photo-less group avatar is its members' faces, drawn the same in the shade | ui, identity, notifications |
| [2026-09.zkma](decisions/2026-09-zkma-the-bridge-offer-and-its-backfill-draw-from-one-ranked-list.md) | The bridge offer and its backfill draw from one ranked list | lora, bridge, custody |
| [2026-09.zu5t](decisions/2026-09-zu5t-content-capture-is-off.md) | Content capture is off | privacy, ui, performance |
| [2026-10.2da4](decisions/2026-10-2da4-a-bluetooth-link-that-feeds-a-file-asks-for-a-short-interval-and-earns-a-larger.md) | A Bluetooth link that feeds a file asks for a short interval and earns a larger budget | ble, mesh |
| [2026-10.2drc](decisions/2026-10-2drc-a-pull-through-carries-a-hop-budget-and-a-deadline.md) | A pull-through carries a hop budget and a deadline | mesh, wire, blobs |
| [2026-10.2kfr](decisions/2026-10-2kfr-a-lookalike-or-invisible-name-collides.md) | A lookalike or invisible name collides, and received names are cleaned | text, interop, identity |
| [2026-10.2r7e](decisions/2026-10-2r7e-pinned-messages.md) | Pinned messages | messages, storage |
| [2026-10.2t49](decisions/2026-10-2t49-wi-fi-aware-sleeps-while-no-aware-phone-is-near.md) | Wi-Fi Aware sleeps while no Aware phone is near, and the person can switch it off | wifi-aware, ble, battery, reliability |
| [2026-10.3sk7](decisions/2026-10-3sk7-an-invite-carries-a-customer-key.md) | An invite carries a customer key, and the app fetches its own ticket | calls, spool, tickets, relays |
| [2026-10.3tee](decisions/2026-10-3tee-internet-plane-voice-calls-use-webrtc-signalled-over-sealed-spool-frames.md) | Internet-plane voice calls use WebRTC signalled over sealed Spool frames | voip, spool, webrtc, privacy |
| [2026-10.3y2s](decisions/2026-10-3y2s-the-knit-watch-face-is-a-wff-v4-face-fed-by-a-ring-complication.md) | The Knit watch face is a WFF v4 face fed by a ring complication | wear, ui |
| [2026-10.47rw](decisions/2026-10-47rw-a-keystore-refusal-is-not-proof-a-secret-is-gone.md) | A Keystore refusal is not proof a secret is gone | crypto, storage, reliability |
| [2026-10.486r](decisions/2026-10-486r-instant-communication-mode-stands-down-for-bluetooth-audio-and-a-lonely-phone.md) | Instant Communication Mode stands down for Bluetooth audio and a lonely phone, and matches the Wi-Fi channel | wifi-aware, battery, reliability |
| [2026-10.4cyt](decisions/2026-10-4cyt-search-in-this-chat-is-the-search-screen-scoped-to-one-thread.md) | Search in this chat is the search screen scoped to one thread, and its hit is handed back to the open thread | ui, search, navigation |
| [2026-10.4mjm](decisions/2026-10-4mjm-a-race-loser-re-adopts-its-abandoned-init-when-the-peer-answers-it.md) | A race loser re-adopts its abandoned init when the peer answers it | crypto, pfs, recovery |
| [2026-10.59fu](decisions/2026-10-59fu-a-reaction-to-your-message-notifies-and-can-head-the-chat-list.md) | A reaction to your message notifies and can head the chat list | ui, notifications, receipts |
| [2026-10.5buf](decisions/2026-10-5buf-a-bluetooth-file-feed-is-clocked-by-its-receiver-s-reports.md) | A Bluetooth file feed is clocked by its receiver's reports | ble, mesh, blobs |
| [2026-10.5hzt](decisions/2026-10-5hzt-a-transfer-s-ready-is-sent-until-the-receiver-connects.md) | A transfer's READY is sent until the receiver connects, and a send that ended short is retried from its card | transfer, ui |
| [2026-10.697m](decisions/2026-10-697m-a-bluetooth-link-this-phone-can-show-is-dead-goes-down.md) | A Bluetooth link this phone can show is dead goes down, and a peer that has sent a KEEPALIVE answers one | ble, transport, wire |
| [2026-10.6e5t](decisions/2026-10-6e5t-a-blob-is-fetched-from-the-best-neighbour-that-says-it-holds-it.md) | A blob is fetched from the best neighbour that says it holds it | mesh, wire, blobs |
| [2026-10.6h2g](decisions/2026-10-6h2g-everyone-is-one-mention-per-member.md) | @everyone is one mention per member | mentions, groups |
| [2026-10.79j9](decisions/2026-10-79j9-the-nearby-room-drops-attachments-it-cannot-screen-on-receipt.md) | The Nearby room drops attachments it cannot screen on receipt | moderation, mesh |
| [2026-10.79yb](decisions/2026-10-79yb-a-call-with-no-live-path-is-a-walkie-talkie-over-the-mesh.md) | A call with no live path is a walkie-talkie over the mesh | calls, voice |
| [2026-10.7mqm](decisions/2026-10-7mqm-custody-evicts-from-the-largest-sender-bucket-first.md) | Custody evicts from the largest sender bucket first | custody, convergence, security |
| [2026-10.8hmx](decisions/2026-10-8hmx-an-animated-picture-keeps-its-frames.md) | An animated picture keeps its frames | attachments, privacy |
| [2026-10.8hn6](decisions/2026-10-8hn6-a-sealed-dm-receipt-is-re-sealed-only-for-a-new-era.md) | A sealed DM receipt is re-sealed only for a new era, a lost receipt, or past its re-arm floor | receipts, ratchet, custody |
| [2026-10.8jwn](decisions/2026-10-8jwn-a-bluetooth-file-feed-splits-one-pace-budget-across-the-links-it-feeds.md) | A Bluetooth file feed splits one pace budget across the links it feeds | ble, mesh |
| [2026-10.8kfx](decisions/2026-10-8kfx-a-phone-lives-on-one-home-relay-and-a-conversation-names-its-relays.md) | A phone lives on one home relay and a conversation names its relays | spool, wire, settings |
| [2026-10.8t2y](decisions/2026-10-8t2y-a-files-ticket-unlocks-this-phone-s-uploads.md) | A files ticket unlocks this phone's uploads, and each gate is read from its own bit | calls, spool, tickets, attachments |
| [2026-10.97vs](decisions/2026-10-97vs-typing-indicators-ride-the-spool-s-signal-lane.md) | Typing indicators ride the spool's signal lane | spool, wire, privacy, settings |
| [2026-10.9qr4](decisions/2026-10-9qr4-an-inbound-frame-s-id-has-the-shape-its-type-is-minted-with.md) | An inbound frame's id has the shape its type is minted with | wire, custody, spool, security |
| [2026-10.9rh6](decisions/2026-10-9rh6-block-on-send-only-in-the-public-rooms.md) | Block on send only in the public rooms | moderation, privacy |
| [2026-10.9utz](decisions/2026-10-9utz-the-ble-presence-set-is-enabled-again-after-every-connection.md) | The BLE presence set is enabled again after every connection | ble, mesh |
| [2026-10.9wvr](decisions/2026-10-9wvr-an-epoch-gone-sealed-to-an-epoch-we-retired-behind-the-peer-s-own-ack-is-never-r.md) | An EPOCH_GONE sealed to an epoch we retired behind the peer's own ack is never reset evidence | crypto, pfs, recovery |
| [2026-10.a239](decisions/2026-10-a239-the-field-log-is-kept-on-the-phone-and-handed-over-only-by-the-user.md) | The field log is kept on the phone and handed over only by the user | privacy, diagnostics, bluetooth |
| [2026-10.a4pm](decisions/2026-10-a4pm-a-lora-dm-waits-for-its-recipient-to-be-heard.md) | A LoRa DM waits for its recipient to be heard | lora, dm |
| [2026-10.a5yj](decisions/2026-10-a5yj-a-contact-s-direct-internet-link-is-an-on-demand.md) | A contact's direct Internet link is an on-demand, long-range MeshTransport child | mesh, spool, transport, privacy, wire |
| [2026-10.aajj](decisions/2026-10-aajj-knit-teaches-its-board-a-pinned-contact-s-key-with-add-contact-on-a-pki-refusal.md) | Knit teaches its board a pinned contact's key with add_contact on a PKI refusal | lora |
| [2026-10.am8d](decisions/2026-10-am8d-voice-notes-are-transcribed-on-tap-and-the-text-is-kept-on-the-row.md) | Voice notes are transcribed on tap and the text is kept on the row | voice, ml |
| [2026-10.b8yf](decisions/2026-10-b8yf-a-bluetooth-link-s-acl-is-armed-to-idle-out-when-its-channel-closes.md) | A Bluetooth link's ACL is armed to idle out when its channel closes | ble, transport |
| [2026-10.d44b](decisions/2026-10-d44b-low-power-mode-makes-the-phone-a-bluetooth-leaf.md) | Low-power mode makes the phone a Bluetooth leaf | battery, mesh, bluetooth, wifi-aware, power |
| [2026-10.d62w](decisions/2026-10-d62w-identity-slurs-are-blocked-by-a-word-list-in-every-conversation.md) | Identity slurs are blocked by a word list in every conversation, not only the Nearby room | moderation, privacy |
| [2026-10.dmgw](decisions/2026-10-dmgw-a-reset-s-re-seal-goes-out-twice.md) | A reset's re-seal goes out twice, the second past the routers' dedup window | crypto, custody |
| [2026-10.dn2a](decisions/2026-10-dn2a-a-spool-changes-its-commons-rooms-without-a-restart.md) | A spool changes its commons rooms without a restart, closing only a changed room's members | spool, commons |
| [2026-10.e42d](decisions/2026-10-e42d-a-frame-records-the-phone-radio-it-arrived-on.md) | a frame records the phone radio it arrived on, not just Nearby | mesh, data, diagnostics |
| [2026-10.f7gg](decisions/2026-10-f7gg-a-blob-is-asked-of-the-likeliest-holder-first.md) | A blob is asked of the likeliest holder first, then of every neighbour | mesh, attachments, blob-exchange, wifi-aware |
| [2026-10.f82h](decisions/2026-10-f82h-no-coroutine-cancellation-cuts-a-delivery-the-router-admitted.md) | no coroutine cancellation cuts a delivery the router admitted | mesh, custody, spool |
| [2026-10.fcrd](decisions/2026-10-fcrd-a-switched-off-call-kind-is-answered-no-answer.md) | A switched-off call kind is answered no answer, and blocking already silences a call | calls, settings |
| [2026-10.fm8z](decisions/2026-10-fm8z-public-wording.md) | Public wording: Knit is funded by supporters, and Knit Anywhere is their thank-you | copy, spool, anywhere |
| [2026-10.fw8g](decisions/2026-10-fw8g-relayed-radio-mesh-traffic-is-indirect-reach.md) | Relayed radio-mesh traffic is indirect reach | mesh, ui |
| [2026-10.fzsy](decisions/2026-10-fzsy-anrs-the-platform-recorded-are-imported-into-the-crash-store-with-their-thread-d.md) | ANRs the platform recorded are imported into the crash store with their thread dumps | crash-reports, reliability, android |
| [2026-10.g24x](decisions/2026-10-g24x-a-picture-goes-to-its-linked-recipient-first.md) | A picture goes to its linked recipient first, one Bluetooth copy at a time | ble, mesh, blobs |
| [2026-10.gcrd](decisions/2026-10-gcrd-a-dm-receive-chain-is-keyed-by-the-root-that-derived-it.md) | A DM receive chain is keyed by the root that derived it | crypto, pfs, data |
| [2026-10.gpa3](decisions/2026-10-gpa3-a-quote-is-checked-against-the-original-it-names.md) | A quote is checked against the original it names | chat, moderation, security |
| [2026-10.gtmm](decisions/2026-10-gtmm-compose-previews-are-screenshot-tested-on-the-alpha-preview-plugin.md) | Compose previews are screenshot-tested on the alpha preview plugin | testing, toolchain, ui |
| [2026-10.hmfe](decisions/2026-10-hmfe-a-short-video-is-re-encoded-small-before-it-is-sent.md) | A short video is re-encoded small before it is sent | attachments, wire, moderation |
| [2026-10.hr9f](decisions/2026-10-hr9f-custody-serves-a-group-s-frames-to-any-peer.md) | Custody serves a group's frames to any peer | custody, groups |
| [2026-10.j67x](decisions/2026-10-j67x-our-unanswered-reset-keeps-the-scope-it-replaced-and-may-refill-it-with-the-rese.md) | Our unanswered reset keeps the scope it replaced and may refill it with the reset alone | crypto, pfs, spool |
| [2026-10.jbsa](decisions/2026-10-jbsa-conversation-shortcuts-follow-the-chat-list.md) | Conversation shortcuts follow the chat list | notifications, contacts, ui |
| [2026-10.jend](decisions/2026-10-jend-a-meshcore-board-floods-only-the-nearby-room-and-keeps-dms-to-its-neighbours.md) | A MeshCore board floods only the Nearby room and keeps DMs to its neighbours | lora, meshcore, airtime |
| [2026-10.jgeg](decisions/2026-10-jgeg-a-profile-frame-over-8-kib-is-refused-at-the-door-and-in-custody.md) | A profile frame over 8 KiB is refused at the door and in custody | custody, security |
| [2026-10.js2p](decisions/2026-10-js2p-ask-before-large-bluetooth-only-downloads.md) | Ask before large Bluetooth-only downloads | blobs, ui, wire |
| [2026-10.k8ge](decisions/2026-10-k8ge-a-name-clash-fades-a-week-after-the-look-alike-was-last-heard.md) | A name clash fades a week after the look-alike was last heard | identity, ui, contacts |
| [2026-10.kw29](decisions/2026-10-kw29-a-call-whose-microphone-captures-only-zeros-falls-back-to-the-recognition-source.md) | A call whose microphone captures only zeros falls back to the recognition source | calls, audio, reliability |
| [2026-10.kxnw](decisions/2026-10-kxnw-a-call-between-neighbours-carries-its-media-over-a-wi-fi-direct-group.md) | A call between neighbours carries its media over a Wi-Fi Direct group | calls, wifi-direct, transfer |
| [2026-10.m4fk](decisions/2026-10-m4fk-a-scope-config-is-kept-per-issuer-and-sealed-only-under-a-confirmed-session.md) | A scope config is kept per issuer and sealed only under a confirmed session | crypto, spool, wire |
| [2026-10.mptm](decisions/2026-10-mptm-an-attachment-keeps-the-identity-it-arrived-under.md) | An attachment keeps the identity it arrived under | attachments, crypto, privacy, custody |
| [2026-10.mqzv](decisions/2026-10-mqzv-custody-refuses-a-frame-whose-signed-bytes-exceed-60-kib.md) | Custody refuses a frame whose signed bytes exceed 60 KiB | custody, security |
| [2026-10.mr88](decisions/2026-10-mr88-own-stun-and-turn-servers-replace-the-spool-s-per-kind.md) | Own STUN and TURN servers replace the spool's per kind | calls, spool, settings |
| [2026-10.nsr7](decisions/2026-10-nsr7-a-file-s-receiver-reports-its-progress.md) | A file's receiver reports its progress, and the holder times parked asks by it | ble, mesh, blobs |
| [2026-10.nxfb](decisions/2026-10-nxfb-a-blob-is-not-asked-of-a-peer-streaming-to-us.md) | A blob is not asked of a peer streaming to us, and a fed file stays in flight while its link keeps feeding | mesh, attachments, blob-exchange, bluetooth |
| [2026-10.nz3g](decisions/2026-10-nz3g-walkie-bursts-are-transcribed-on-the-receiver-by-a-model-it-downloads.md) | Walkie bursts are transcribed on the receiver by a model it downloads | calls, voice, ml |
| [2026-10.p95v](decisions/2026-10-p95v-a-message-s-formatting-is-style-ranges-beside-a-plain-body.md) | A message's formatting is style ranges beside a plain body | wire, ui, data, crypto |
| [2026-10.pfzn](decisions/2026-10-pfzn-a-phone-relays-through-the-turn-box-nearest-it.md) | a phone relays through the TURN box nearest it | turn, calls, spool, anywhere |
| [2026-10.pj9w](decisions/2026-10-pj9w-ble-discovery-waits-run-on-the-elapsed-clock.md) | BLE discovery waits run on the elapsed clock, and a dial wakes when its dwell ripens | ble, transport, power |
| [2026-10.qjap](decisions/2026-10-qjap-android-refuses-a-signed-envelope-whose-text-isn-t-utf-8.md) | Android refuses a signed envelope whose text isn't UTF-8, as iOS does | wire, crypto, interop |
| [2026-10.qpja](decisions/2026-10-qpja-a-renamed-house-relay-is-folded-to-its-new-name-on-every-start.md) | A renamed house relay is folded to its new name on every start | spool, anywhere, settings |
| [2026-10.r99s](decisions/2026-10-r99s-supporter-badges-ride-the-sealed-profile-only.md) | Supporter badges ride the sealed profile only, verified on display | profile, wire, anywhere, ui |
| [2026-10.rn9j](decisions/2026-10-rn9j-mine-spool-pow-stamps-only-when-a-spool-demands-one.md) | Mine spool PoW stamps only when a spool demands one | spool, pow |
| [2026-10.rp3s](decisions/2026-10-rp3s-the-lora-plane-airs-only-its-user-s-own-frames.md) | the LoRa plane airs only its user's own frames | lora |
| [2026-10.ryak](decisions/2026-10-ryak-the-ble-presence-advert-runs-at-full-power.md) | The BLE presence advert runs at full power | ble, mesh, power |
| [2026-10.rysj](decisions/2026-10-rysj-gradle-verifies-every-downloaded-artifact-against-committed-checksums-and-keys.md) | Gradle verifies every downloaded artifact against committed checksums and keys | build, release |
| [2026-10.s3ep](decisions/2026-10-s3ep-a-free-ticket-lets-a-phone-send-small-photos-through-a-files-gated-relay.md) | A free ticket lets a phone send small photos through a files-gated relay | calls, spool, tickets, attachments |
| [2026-10.s7wg](decisions/2026-10-s7wg-a-developer-view-reads-only-what-this-phone-already-holds.md) | a developer view reads only what this phone already holds, behind one build flag and one switch | diagnostics, ui, privacy |
| [2026-10.swst](decisions/2026-10-swst-art-s-whitespace-is-the-law-for-both-ports.md) | ART's whitespace is the law for both ports | text, interop, testing |
| [2026-10.swvp](decisions/2026-10-swvp-live-calls.md) | Live calls, mesh calls, speech and Knit Anywhere are four build flags | calls, build, tickets |
| [2026-10.t2h6](decisions/2026-10-t2h6-a-message-is-translated-on-the-reader-s-tap-by-a-model-the-phone-downloads.md) | A message is translated on the reader's tap by a model the phone downloads | ml, ui, moderation, privacy |
| [2026-10.ug4a](decisions/2026-10-ug4a-one-lora-airtime-budget.md) | One LoRa airtime budget, read off the board | lora |
| [2026-10.unqn](decisions/2026-10-unqn-a-clean-bounded-picture-is-stripped-not-re-encoded.md) | A clean, bounded picture is stripped, not re-encoded | attachments, privacy |
| [2026-10.vy27](decisions/2026-10-vy27-a-dm-photo-its-recipient-provably-holds-never-goes-up-to-a-spool.md) | A DM photo its recipient provably holds never goes up to a spool | spool, attachments |
| [2026-10.w3dw](decisions/2026-10-w3dw-a-phone-that-cannot-survive-hosting-a-wi-fi-direct-group-never-hosts-one.md) | A phone that cannot survive hosting a Wi-Fi Direct group never hosts one | wifi-direct, transfer, calls, reliability |
| [2026-10.wbua](decisions/2026-10-wbua-calls-register-with-telecom-through-core-telecom.md) | Calls register with Telecom through core-telecom, which owns their audio route | calls, audio |
| [2026-10.whkk](decisions/2026-10-whkk-faces-in-a-photo-being-sent-are-found-on-the-phone-by-yunet.md) | faces in a photo being sent are found on the phone by YuNet, at the photo's own size | privacy, ml, attachments |
| [2026-10.wk3m](decisions/2026-10-wk3m-a-customer-key-s-requests-carry-a-keystore-device-proof.md) | a customer key's requests carry a Keystore device proof | anywhere, tickets, keystore, privacy |
| [2026-10.wqu2](decisions/2026-10-wqu2-one-spool-runs-several-commons-rooms.md) | One spool runs several commons rooms, each named in HELLO by a one-way tag | spool, commons |
| [2026-10.wtyc](decisions/2026-10-wtyc-a-cut-attachment-resumes-from-the-bytes-the-receiver-kept.md) | A cut attachment resumes from the bytes the receiver kept | mesh, attachments, wire, blob-exchange |
| [2026-10.x9fa](decisions/2026-10-x9fa-lora-dms-ride-as-compact-pair-sealed-unicasts.md) | LoRa DMs ride as compact pair-sealed unicasts | lora, crypto |
| [2026-10.xgwj](decisions/2026-10-xgwj-a-forced-group-rekey-retires-the-send-chain.md) | A forced group rekey retires the send chain, never reuses its epoch | crypto, groups |
| [2026-10.xhfr](decisions/2026-10-xhfr-the-commons-takes-reactions-and-keyed-attachments-and-notices-a-rotated-invite.md) | The commons takes reactions and keyed attachments and notices a rotated invite | spool, commons |
| [2026-10.xkp4](decisions/2026-10-xkp4-a-ticket-goes-once-per-connection.md) | a ticket goes once per connection, only to its own host, and STUN rides hello | calls, spool, turn, tickets |
| [2026-10.xukf](decisions/2026-10-xukf-message-notifications-play-knit-s-own-sound.md) | Message notifications play Knit's own sound, a Morse K in felt | notifications, ui |
| [2026-10.y9qh](decisions/2026-10-y9qh-a-receiver-shows-how-far-an-incoming-attachment-has-got.md) | A receiver shows how far an incoming attachment has got | mesh, attachments, wire, ui |
| [2026-10.yvn6](decisions/2026-10-yvn6-ble-links-step-down-to-the-coded-phy-at-range.md) | BLE links step down to the Coded PHY at range | ble, mesh, power |
| [2026-10.zeja](decisions/2026-10-zeja-what-s-new.md) | What's New: a chat-list card, bundled announcements | ui, onboarding |
| [2026-11.264w](decisions/2026-11-264w-a-link-proves-the-node-id-its-hello-claims.md) | A link proves the node id its HELLO claims | mesh, security |
| [2026-11.29m7](decisions/2026-11-29m7-knit-installs-its-own-update-from-a-nearby-contact.md) | Knit installs its own update from a nearby contact | transfer, release, wire, security, privacy |
| [2026-11.43f7](decisions/2026-11-43f7-a-bluetooth-link-s-reader-waits-for-room-instead-of-dropping.md) | A Bluetooth link's reader waits for room instead of dropping | bluetooth, mesh |
| [2026-11.4ckq](decisions/2026-11-4ckq-a-peer-s-advertised-photo-is-stored-at-once-and-re-wanted-from-the-database.md) | a peer's advertised photo is stored at once and re-wanted from the database | blobs, contacts |
| [2026-11.7527](decisions/2026-11-7527-stories-ride-as-one-dm-form-frame-sealed-to-an-audience-key.md) | stories ride as one DM-form frame sealed to an audience key, or as a Nearby room post | stories, wire, crypto, custody, privacy |
| [2026-11.7t9z](decisions/2026-11-7t9z-versioncode-is-derived-from-versionname-so-a-hotfix-never-outranks-the-next-line.md) | versionCode is derived from versionName so a hotfix never outranks the next line's pre-releases | build, release, versioning |
| [2026-11.82s7](decisions/2026-11-82s7-the-mesh-service-s-alarms-call-into-the-running-service.md) | The mesh service's alarms call into the running service, never start it | service, power, reliability |
| [2026-11.89gg](decisions/2026-11-89gg-an-android-phone-reads-a-blinded-gatt-payload-as-a-blinded-sighting.md) | An Android phone reads a blinded GATT payload as a blinded sighting | ble, mesh, privacy |
| [2026-11.8mhs](decisions/2026-11-8mhs-a-link-seals-everything-after-an-ephemeral-key-exchange.md) | A link seals everything after an ephemeral key exchange | mesh, security |
| [2026-11.8zm5](decisions/2026-11-8zm5-the-host-puts-a-wi-fi-direct-group-on-a-channel-its-peer-can-join.md) | The host puts a Wi-Fi Direct group on a channel its peer can join | transfer, calls, wire |
| [2026-11.acs5](decisions/2026-11-acs5-detekt-runs-only-type-resolved.md) | detekt runs only type-resolved, on every source folder | build, toolchain, static-analysis |
| [2026-11.b37x](decisions/2026-11-b37x-hiding-a-known-node-is-presentation-only.md) | Hiding a known node is presentation only | contacts, diagnostics, ui |
| [2026-11.b9q8](decisions/2026-11-b9q8-our-own-upload-is-not-the-peer-s-presence.md) | Our own upload is not the peer's presence, and a route needs live evidence | spool, lora, mesh |
| [2026-11.bmks](decisions/2026-11-bmks-custody-carries-for-delivery.md) | custody carries for delivery, and stores agree only below the row cap | custody, mesh |
| [2026-11.d97g](decisions/2026-11-d97g-post-quantum-key-agreement-ships-additively-and-the-wire-break-makes-it-mandator.md) | post-quantum key agreement ships additively and the wire break makes it mandatory | crypto, wire, security, pfs, identity, interop |
| [2026-11.dgj2](decisions/2026-11-dgj2-a-restore-carries-each-dm-scope-so-its-reset-reaches-a-relay-only-contact.md) | a restore carries each DM scope so its reset reaches a relay-only contact | backup, spool, ratchet |
| [2026-11.dgvf](decisions/2026-11-dgvf-media-links-and-files-lists.md) | Media, links and files lists the thread's own rows, screened as the chat screens them | ui, attachments, chat |
| [2026-11.ejn8](decisions/2026-11-ejn8-translation-models-go-phone-to-phone-over-a-direct-transfer.md) | Translation models go phone to phone over a direct transfer | transfer, ml, wire, privacy |
| [2026-11.f4d3](decisions/2026-11-f4d3-a-meshcore-board-s-name-is-its-owner-s-handle-and-post-consent-follows-it.md) | a MeshCore board's name is its owner's handle and post consent follows it | lora, meshcore, privacy |
| [2026-11.f8pg](decisions/2026-11-f8pg-an-update-of-knit-restarts-the-mesh-like-a-reboot-does.md) | An update of Knit restarts the mesh like a reboot does | reliability, service, android |
| [2026-11.gsqu](decisions/2026-11-gsqu-a-meshcore-board-is-a-second-lora-plane-over-one-neutral-core.md) | a MeshCore board is a second LoRa plane over one neutral core | lora, meshcore, crypto, airtime |
| [2026-11.j8pf](decisions/2026-11-j8pf-an-onboarding-starting-point-supplies-the-defaults.md) | An onboarding starting point supplies the defaults, and the person's own values outrank it | settings, onboarding, privacy, battery |
| [2026-11.jkmw](decisions/2026-11-jkmw-a-blob-custody-held-when-it-arrived-is-accounted-once-custody-drops-it.md) | A blob custody held when it arrived is accounted once custody drops it | spool, custody |
| [2026-11.khhj](decisions/2026-11-khhj-an-evicted-own-profile-goes-back-as-the-bytes-we-kept.md) | an evicted own profile goes back as the bytes we kept, never re-minted | mesh, profiles, custody |
| [2026-11.mfbq](decisions/2026-11-mfbq-a-callee-with-no-live-path-declines-no-route-unrung.md) | A callee with no live path declines no_route unrung, and the caller re-places it as a mesh call | calls |
| [2026-11.nsbf](decisions/2026-11-nsbf-a-block-also-holds-a-person-s-profile-presentation.md) | A block also holds a person's profile presentation | moderation, privacy, security, profile, contacts |
| [2026-11.p6dk](decisions/2026-11-p6dk-a-received-mention-is-highlighted-only-under-a-name-the-reader-gives-that-person.md) | A received mention is highlighted only under a name the reader gives that person | mentions, names |
| [2026-11.p76f](decisions/2026-11-p76f-a-restart-keeps-the-spool-s-accounted-set.md) | A restart keeps the spool's accounted set, except what may open later | spool, custody, crypto |
| [2026-11.pk9u](decisions/2026-11-pk9u-chat-menus.md) | Chat menus, sheets and confirmations draw in the chat's own window | ui |
| [2026-11.qu98](decisions/2026-11-qu98-a-message-request-s-attachments-wait-for-acceptance.md) | a message request's attachments wait for acceptance | blobs, messages, security |
| [2026-11.rd8y](decisions/2026-11-rd8y-a-walkie-call-can-send-hands-free-on-the-voice.md) | A walkie call can send hands-free on the voice | calls, voice |
| [2026-11.rk6d](decisions/2026-11-rk6d-a-sticker-is-read-off-its-bytes-and-kept-on-the-phone.md) | A sticker is read off its bytes and kept on the phone | attachments, ui, data |
| [2026-11.ry36](decisions/2026-11-ry36-a-group-mesh-call-is-an-open-walkie-channel-on-its-group.md) | A group mesh call is an open walkie channel on its group | calls, wire, crypto, groups |
| [2026-11.sc3w](decisions/2026-11-sc3w-adding-someone-sends-them-a-request-to-add-you-back.md) | Adding someone sends them a request to add you back | contacts, crypto |
| [2026-11.sfms](decisions/2026-11-sfms-a-reset-the-replacement-floor-refuses-is-re-opened-when-the-floor-ends.md) | A reset the replacement floor refuses is re-opened when the floor ends | crypto, pfs, recovery |
| [2026-11.sp7k](decisions/2026-11-sp7k-per-chat-mute-is-a-local-notification-gate.md) | Per-chat mute is a local notification gate | notifications, messages |
| [2026-11.spw6](decisions/2026-11-spw6-knit-dist-is-readied-to-rotate-in-place-to-an-offline-p-384-key.md) | knit-dist rotates in place to an offline P-384 key, API 33 and later first | release, fdroid, security, signing, transfer, post-quantum |
| [2026-11.sv25](decisions/2026-11-sv25-a-picture-carries-its-thumbhash.md) | A picture carries its ThumbHash | attachments, wire, ui |
| [2026-11.tesy](decisions/2026-11-tesy-a-custody-annex-keeps-quota-evicted-frames-outside-the-digest.md) | a custody annex keeps quota-evicted frames outside the digest | custody, convergence, store-and-forward, relay |
| [2026-11.tj49](decisions/2026-11-tj49-a-declared-language-overrules-sure-words-when-only-it-can-be-translated.md) | a declared language overrules sure words when only it can be translated | ml, ui |
| [2026-11.tmkt](decisions/2026-11-tmkt-the-mesh-starts.md) | the mesh starts, stops and restarts on one worker thread, never the main thread | reliability, service, android |
| [2026-11.u5je](decisions/2026-11-u5je-diagnostics-shows-link-encryption-and-presence-keys.md) | Diagnostics shows link encryption and presence keys | diagnostics, crypto |
| [2026-11.ut8g](decisions/2026-11-ut8g-a-spool-url-s-authority-is-a-bare-host-and-port.md) | a spool URL's authority is a bare host and port, one rule for every door and the dialer | spool, security, privacy |
| [2026-11.vdx4](decisions/2026-11-vdx4-a-uri-another-app-hands-knit-is-read-only-through-someone-else-s-provider.md) | A URI another app hands Knit is read only through someone else's provider | security, attachments, privacy |
| [2026-11.xp6d](decisions/2026-11-xp6d-a-bluetooth-advert-names-a-rotating-tag.md) | A Bluetooth advert names a rotating tag, not the node id | ble, mesh, privacy, wire, crypto |
| [2026-11.y4pc](decisions/2026-11-y4pc-a-name-is-screened-by-the-word-lists-when-it-is-set-and-when-it-is-drawn.md) | A name is screened by the word lists when it is set and when it is drawn | moderation, identity, privacy, contacts |
| [2026-11.z6jw](decisions/2026-11-z6jw-read-receipts-ride-the-delivery-receipt-as-a-read-mask.md) | Read receipts ride the delivery receipt as a read mask | receipts, wire, lora, custody, ui |
| [2026-11.zmc6](decisions/2026-11-zmc6-a-release-build-fails-on-an-r8-cast-to-a-class-newer-than-minsdk.md) | a release build fails on an R8 cast to a class newer than minSdk | build, release, r8 |
| [2026-11.zpdc](decisions/2026-11-zpdc-a-member-who-left-changes-neither-the-group-s-photo-nor-its-name-until-they-rejo.md) | A member who left changes neither the group's photo nor its name until they rejoin | groups |
| [2026-12.7fay](decisions/2026-12-7fay-android-10-keeps-one-l2cap-listener.md) | Android 10 keeps one L2CAP listener, parked and never churned | ble, bluetooth, privacy |
| [2026-12.8rpk](decisions/2026-12-8rpk-appearance-presets.md) | Appearance presets: accent palettes, pure black, chat text size and patterns | ui, theme, settings |
| [2026-12.9f2t](decisions/2026-12-9f2t-hardware-push-to-talk-buttons-talk-in-a-walkie-or-record-a-note.md) | Hardware push-to-talk buttons talk in a walkie or record a note | calls, ble, privacy, security |
| [2026-12.ajfq](decisions/2026-12-ajfq-a-tick-to-someone-who-added-us-does-not-answer-their-add.md) | A tick to someone who added us does not answer their add | crypto, receipts, contacts, privacy, groups |
| [2026-12.ak69](decisions/2026-12-ak69-a-peer-s-nickname-is-local-and-never-leaves-the-phone.md) | A peer's nickname is local and never leaves the phone | contacts, ui |
| [2026-12.aubq](decisions/2026-12-aubq-a-staged-photo-is-edited-in-place.md) | A staged photo is edited in place, from its staged bytes | attachments, ui, privacy |
| [2026-12.awwd](decisions/2026-12-awwd-an-edit-is-a-numbered-reply-that-replaces-the-message-it-quotes.md) | an edit is a numbered reply that replaces the message it quotes | messages, wire, crypto, convergence |
| [2026-12.cpjy](decisions/2026-12-cpjy-a-receiver-resolves-a-pack-sticker-from-its-own-pack.md) | A receiver resolves a pack sticker from its own pack | attachments, wire, crypto, lora, privacy |
| [2026-12.d33r](decisions/2026-12-d33r-a-bluetooth-scan-the-location-rules-silence-is-not-healthy.md) | a Bluetooth scan the location rules silence is not healthy | bluetooth, reliability, android, permissions |
| [2026-12.f92p](decisions/2026-12-f92p-a-group-mesh-call-crosses-a-spool-as-casts-where-a-member-has-no-radio-path.md) | a group mesh call crosses a spool as casts where a member has no radio path | calls, spool, wire, groups |
| [2026-12.fc65](decisions/2026-12-fc65-a-group-mesh-call-rides-a-wi-fi-direct-group-one-member-hosts.md) | a group mesh call rides a Wi-Fi Direct group one member hosts, and Bluetooth bridges the members off it | calls, wifi, groups, bluetooth |
| [2026-12.k5bq](decisions/2026-12-k5bq-a-picture-fills-its-bubble-edge-to-edge.md) | A picture fills its bubble edge to edge | ui, attachments |
| [2026-12.mkne](decisions/2026-12-mkne-a-lora-trunk-joins-two-pockets.md) | a LoRa trunk joins two pockets, and the operator answers for the band | lora, mesh, airtime, custody |
| [2026-12.p57z](decisions/2026-12-p57z-a-pair-holds-a-set-of-dm-sessions.md) | a pair holds a set of DM sessions, and adding one never destroys another | crypto, pfs, recovery, wire, interop |
| [2026-12.qu5z](decisions/2026-12-qu5z-knit-runs-its-own-f-droid-binary-repository-at-fdroid-getknit-app.md) | Knit runs its own F-Droid binary repository at fdroid.getknit.app | release, fdroid, signing, distribution |
| [2026-12.tpnz](decisions/2026-12-tpnz-photo-albums.md) | Photo albums: one message per picture, tagged | messages, wire |
| [2026-12.traq](decisions/2026-12-traq-a-disappearing-message-is-deleted-from-both-phones.md) | a disappearing message is deleted from both phones, not made undecryptable | messages, storage, privacy, wire, convergence |
| [2026-12.tv8z](decisions/2026-12-tv8z-a-deleted-group-request-stays-deleted-until-a-contact-writes-in-it.md) | A deleted group request stays deleted until a contact writes in it | contacts, crypto |
| [2026-12.xhy9](decisions/2026-12-xhy9-sticker-packs-come-from-other-apps-through-a-consented-import.md) | Sticker packs come from other apps through a consented import | attachments, ui, distribution |
| [2026-12.zffz](decisions/2026-12-zffz-a-peer-s-local-photo-is-local-and-never-leaves-the-phone.md) | A peer's local photo is local and never leaves the phone | contacts, ui |
