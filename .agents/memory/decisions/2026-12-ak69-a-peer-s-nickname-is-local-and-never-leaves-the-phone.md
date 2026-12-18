---
id: "2026-12.ak69"
slug: a-peer-s-nickname-is-local-and-never-leaves-the-phone
title: "A peer's nickname is local and never leaves the phone"
date: 2026-12-17
topics: [contacts, ui]
---

# ADR 2026-12.ak69 — A peer's nickname is local and never leaves the phone

Status: Accepted (2026-12-17)

**What was observed.** A person's name in Knit is whatever they typed into their own profile. Users want to call
someone what they know them as ("Mom", "Sam from work"), the way a phone's address book does. ADR 2026-09.hknx noted the
gap: the profile offered no local nickname. Any name the app shows can also leave the phone: a mention writes its label
into the message body and the `Mention` token, a reply quotes its author's name (`ReplyRef.author`), and the debug USB
control composes both for its client.

**What changed.**

- **Storage.** One `peer_nicknames` table (`PeerNicknameEntity`: node id, nickname, our clock at the write), DB v46,
  carried in a backup. It is not a column on `peers`: `PeerRepository.sweepCap` evicts rows, and every profile upsert
  replaces the whole row. The nickname is the user's own word, so it outlives both, as `peer_pq_pins` does.
  `PeerRepository.setNickname` cleans it like a received name (`TextLimits.cleanReceived`, cut to
  `TextLimits.DISPLAY_NAME`). A nickname that reads blank by `NameKey` clears it.
- **One resolver, two indexes.** `PeerLabels.index` takes `nicknames`. A nicknamed id is labelled under its nickname,
  whatever name a caller passes. The Content-filtering presenter never hides it, since the user wrote it, as with our own
  name. It clashes like any name: a stranger who names themselves "Mom" gets an alias suffix, and so does the nicknamed
  peer. A nicknamed id with no peer row is still a member. `PeerDirectory` holds `labels` (with nicknames: every surface
  on this phone) and `publicLabels` (without: today's index, the same instance when there are none). `labelIndex()` is
  the shown index; every caller of it is a notification, a call screen or a card preview.
- **What Knit sends, writes for others or hands to another app is public.** That is the promise, exactly.
  `PeerDirectory.publicLabel` names a person in all of it: the mention picker inserts the public label
  (`MentionCandidate.displayName`; the nickname rides beside it and matches the query), a reply quotes
  `ChatRow.senderPublicName`, and a shared location's pin is labelled by `ChatRow.locationPinLabel` in the `geo:` intent
  a maps app receives. The USB control reads a directory whose labels are all public (`publicDirectory`), titles
  included, and the debug bridge's logged MSGNOTIF reply titles the thread publicly. `PeerDirectory.mentionTexts` reads
  the public index, because a sender writes the name everyone knows.
- **What the OS shows on this phone's behalf carries the nickname, on purpose.** "Alias replaces name" means the
  phone's own surfaces use it: a notification (and so a watch or car it mirrors to, and a notification-listener app the
  user granted), a conversation shortcut on the launcher, and the caller name Telecom gets (`TelecomCalls`), which a
  car or headset may announce. The nickname field does not opt out of the keyboard's personalised learning; no Knit
  field does today.
- **Where else it shows.** The conversation shortcuts' watch fires on a nickname edit. People search matches the
  nickname, the alias and, for a nicknamed peer, their own name. A MeshCore room post whose claimed name matches a
  nickname gets the clash line (`meshcoreRoomClashKeys`). A crash report redacts nicknames with the other names.
- **A contact signal.** A nicknamed peer never fades (ADR 2026-10.k8ge): `PeerRepository` leaves it out of the stale
  set. `ContactRemover` clears the nickname with the user's other signals (ADR 2026-09.adgd). A block keeps it.
- **UI.** Profile Details' overflow offers Add or Edit nickname (never on our own profile), and `NicknameDialog` saves,
  changes or removes it. Under a nickname, the header says what the person calls themselves.

The alternative a reader reaches for first is to rewrite the stored name, or to label everything with nicknames and
strip them at each send site. Both put the nickname one forgotten call site away from the wire. Two indexes make "which
name goes out" a choice of reader, and every outbound site names `publicLabel`.

**What it costs.** One more index build per directory emission, only while a nickname exists. Our own sent mentions read
`@Alice` in the bubble, not `@Mom`, because the body is what the others received. No wire change, no `WIRE_COMPAT` entry,
nothing paired with knit-ios. iOS can add its own nickname later.

**The trap.** A new site that puts a peer's name into a frame, a body, an intent to another app, a log or a USB or
bridge reply must read `publicLabel`. `label()` and `labelIndex()` may carry the nickname. Regression: `PeerLabelsTest`'s nickname cases,
`PeerRepositoryTest` (public label and mention texts, eviction, the fade), `ChatViewModelTest.aNicknamedSender…`,
`MentionTextTest`, `ContactRemoverTest`, `CrashReportsTest`, `KnitDatabaseMigrationTest` 45 → 46, and the profile's
screen and ViewModel tests.
