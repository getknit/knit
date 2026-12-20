---
id: "2026-12.traq"
slug: a-disappearing-message-is-deleted-from-both-phones
title: "a disappearing message is deleted from both phones, not made undecryptable"
date: 2026-12-19
topics: [messages, storage, privacy, wire, convergence]
---

# ADR 2026-12.traq — a disappearing message is deleted from both phones, not made undecryptable

Status: Proposed (2026-12-19). Nothing is built. The wire gains one sealed label and one capability bit, both
additive, and it is a paired change with knit-ios. The maintainer settled three points on 2026-12-19:

- a receiver's timer starts when the message is first shown;
- each sender sets the timer on their own messages; there is no shared chat setting;
- this ADR is the delete-everywhere design, with the ratchet's limits stated, not the slot-key design.

The second point replaced an earlier decision that any group member may change a group's timer, after two design
rounds showed what a shared setting costs ("What was ruled out").

**What was asked.** Disappearing messages: a timer after which a message is gone from both phones. The question was
whether Knit could go past a display rule (the stories form, ADR 2026-11.7527, where nothing deletes), and make a
message that cannot be decrypted after a point in time.

**What the design pass found.** A first draft sealed each stored message under a per-time-slot key held in Android
Keystore, and deleted the key at the slot's end. It rested on the claim that once a frame is decrypted, every
custody and spool copy of it is noise, even to its recipient. crypto-reviewer and security-reviewer showed that
claim false (2026-12-19):

- **DMs.** `RatchetEngine.Ladder.openFresh` re-derives an epoch from our own epoch private key and the session
  root, which does not ratchet (`docs/FORWARD_SECRECY_RATCHET.md` §4, ADR 016).
  - `RatchetRepository.sweepLocalEpochs` never retires the newest `KEEP_NEWEST_LOCAL_EPOCHS` (3) per peer, and
    retires the rest within `LOCAL_EPOCH_HARD_TTL_MS` (30 days) at most.
  - A send epoch's private key is a `LocalEpoch` too, so the sender's own database can re-open its sends in the same
    windows.
- **The first frames of a session** (`pe = 0`) open with the signed prekey's private key. It is kept about 35 days
  in `identity.key`, which every backup carries (`BackupFormat.ENTRY_IDENTITY`).
- **Groups.** A sender keeps its current send seed until its next epoch, which it mints at its first send after 24 h,
  or after 200 frames. It keeps the previous seed for 48 h after that, and re-seals both to any roster member who asks
  with `CTL_GROUP_KEY_REQ` (`docs/GROUP_FORWARD_SECRECY.md` §7, §9).
- **v1.** A group message drops to v1 when any member is ineligible (GFS §5), and a DM does when the ratchet cannot
  seal (#172). A recorded v1 copy opens with the identity key forever.

So anyone who holds a recorded copy of a frame, and later the phone's database, opens the message after T. The phone
alone has one such copy: custody keeps the frames addressed to us for 24 h. Slot keys would not change that. They
would also add little against a physical extraction: without KeyMint rollback resistance, which most phones do not
grant, deleting a Keystore key is no more final than deleting a database row.

**What is decided.** A timed message is deleted from both phones at its expiry, from every store that holds its
content. The ADR promises exactly that, and states the ratchet's windows as the limit. Making the ratchet itself
forget timed messages is the only route to "cannot be decrypted after T", and it is a separate decision ("What
was ruled out").

## Each sender's own timer

- **Your timer.** Per conversation, each person picks a timer for the messages they send there: Off, 5 minutes,
  1 hour, 8 hours, 1 day, 1 week or 4 weeks. It is local, a setting of this phone for this chat. It is never sent on
  its own, and nobody else can change it.
- **The message carries it.** A timed message carries its timer in one sealed `MessageContentV2` label (the next
  free, 24 today): seconds, as a CBOR uint, 2 to 5 bytes. An untimed message omits it and encodes byte-identically
  to before. The label is the message's own timer, whatever the sender's timer is now. A message in flight, a
  re-seal and an edit all keep the timer the message was sent with.
- **Clamp on receipt.** A received timer is clamped into the menu's range (5 minutes to 4 weeks), and 0 or absent
  means untimed. knit-ios applies the same clamp.
- **The line in the chat.** Each phone keeps, per chat and sender, the timer of that sender's newest message, ranked
  by the author's raw `(sentAt, id)`. When a newer message changes it, the chat draws "Sam's messages now disappear
  after 1 day", or "Sam's messages no longer disappear", before that message. Your own change draws "Your messages
  now disappear after 1 hour".
  - Only the author writes their own entry, so the raw stamps rank it the same on every phone, and an older frame
    arriving late changes nothing. This is ADR 2026-12.awwd's reasoning for its one exception to ADR 2026-09.gdhp.
  - The line is attributed to the frame's authenticated sender, so nobody can change another person's timer, and no
    timer changes without a line.
- **Matching.** When someone else's timer differs from yours, the line offers "Use for mine too", one tap that sets
  your timer to theirs. A group can mix timers, and the chat shows it: the composer shows your timer, and each timed
  bubble shows its own.

## When a copy expires

- **The sender's copy** expires at its first seal plus the timer. A message still waiting to be sealed has not
  started its timer (see "A timed message is never sealed as v1").
- **A receiver's copy** expires when it is first shown on screen plus the timer, as Signal does. Most mesh messages
  arrive in the background, so a timer started on arrival would empty a chat its owner never opened. An unread copy
  expires at arrival plus the timer plus an unread cap of 7 days.
- **Each phone keeps its own time.** No peer-supplied number decides when our copy goes: a sender's stamp from a
  wrong clock would expire every message on arrival.
- **The clock never runs backwards, and one jump never freezes it.** Expiries are kept in a time of Knit's own:
  - within a boot, it advances from an anchor by `SystemClock.elapsedRealtime`, so a wall-clock jump of any size has
    no effect;
  - a new boot is told by `Settings.Global.BOOT_COUNT` changing, or `elapsedRealtime` falling below its persisted
    value, never by a process start alone;
  - at a new boot it re-anchors to the larger of the wall clock and the last persisted value, so winding the clock
    back while the phone is off revives nothing;
  - the value is persisted at every sweep, and a jump is logged.

  A forward jump at boot expires copies early. That loses messages, never privacy. Peers' stamps never move this
  clock.
- **The screen is exact; the sweep is late.** Chat queries hide a row from its expiry on. The deletion runs from an
  alarm that needs no running service:
  - `setAndAllowWhileIdle` (`ELAPSED_REALTIME_WAKEUP`) with a `PendingIntent.getBroadcast` to a manifest
    `BroadcastReceiver`, which runs the sweep under `goAsync()`;
  - armed for the next expiry but never more than an hour ahead, and re-armed at the end of every sweep;
  - also run at every process start, heartbeat and service start.

  An alarm from a broadcast starts a killed process, so the sweep does not depend on `MeshService`. Its delivery
  window is 0.75 of the span, so a copy goes within about 45 minutes of T, sooner on an awake phone. A force-stop,
  or an OEM's block on background starts, clears or holds the alarm, and the copy then goes at Knit's next start
  ("What it does not cover").

## The sweep

It runs at each copy's expiry, and at process start before any screen, notification or shortcut reads a message.
One transaction removes the row and writes its tombstone.

- **The row.** With it go its translation, voice transcript, file name and attachment hashes (the
  `attachmentPlainHash` and `attachmentSourceHash` columns that find a file's earlier identity), plus its reactions,
  read and delivery marks, pin and stored edit.
- **The attachment's bytes** leave `blobs` when no other row names them. Custody's accounting decides when a blob it
  still carries for another phone may go (ADR 2026-11.jkmw), and blobs-reviewer reads that part.
- **Search.** A timed body never enters the FTS4 index (ADR 2026-09.wdfz): the triggers skip timed rows. An FTS4
  segment keeps a deleted row's terms until a merge, so deleting the row is not enough. Timed messages are not
  searchable.
- **Notifications and shortcuts.** Cancel the message's notification, drop it from `NotificationHistory`, drop any
  decoded image of it from the in-memory image cache, and refresh the chat list's summary and the conversation
  shortcuts (ADR 2026-10.jbsa).
- **Edits.**
  - An edit of a timed message carries the original's timer label.
  - An edit that names a tombstoned `(id, sender)` is dropped and acked, not held.
  - An edit that arrives before its original is held in `pending_edits` in plaintext today
    (`PendingEdits.RETENTION_MS`, 48 h). A timed one is held only until its arrival plus its timer plus the unread
    cap, and swept with the rest.
  - The sender's phone offers Edit only while the sender's copy lives, as well as within awwd's 24 h. Receivers
    judge an edit by awwd's rules and the tombstone, never by the sender's expiry, which is on a clock they don't
    have.
- **The file.** `PRAGMA secure_delete` is on for the connection, and a sweep that removed anything ends with
  `wal_checkpoint(TRUNCATE)`. This leaves no remnant in the logical file or its WAL.

## Replies that quote a timed message

A reply carries a snippet of what it quotes, and a receiver stores it (ADR 2026-10.gpa3). That would copy a timed
message's text into a row that outlives it. Every case is handled in the receiver's own store:

- **A reply sent by an honouring build** quoting a timed message carries an empty snippet (ADR 2026-12.awwd's
  `replyTo` shape).
- **A receiver never stores a snippet** whose `replyToId` names a timed row or a tombstoned `(id, sender)`, whatever
  the sender sent. That covers older builds and iOS before its mirror, whose replies carry the text. This is an
  exception to gpa3.
- **A reply that landed before its original.** Custody back-fills newest first, so this order is ordinary. When a
  timed original is stored, the same transaction clears `replyToSnippet` on every row whose `replyToId` and quoted
  author name it.
- **The quote** is drawn live from the original while it exists, and shows "Message expired" after.

An older build keeps a timed message for good and can quote it at any time, so the tombstone outlives the re-serve
window (next section).

## Tombstones

The pre-decrypt exists-gate reads `messages` to answer "already delivered". Once the row is gone, the ratchet opens a
re-served copy again (see above), so a tombstone has to stand in for the row everywhere that question is asked.

- **Keyed on `(id, senderId)`.** It is read in four places:
  - inside `InboundPipeline.alreadyDelivered`, which takes the `heldByOtherSender` branch (#301) when another
    sender's frame names the expired id, so a tombstone answers no stranger;
  - in `loraDirectCopyTaken`;
  - in `MeshManager.delivered`: the custody replay, the replays when a seed lands, and the replay sweep of
    knit/knit-next#56;
  - in the reply-snippet rule above.

  A frame that meets a tombstone is acked the way `acknowledge` acks a held row.
- **Kept until the copy's expiry plus 35 days**: the 4-week maximum timer plus the unread cap, so an older build's
  late quote still meets it. That is always past the re-serve window, the arrival plus 24 h of custody plus 48 h of
  spool plus `MAX_FUTURE_SKEW_MS` that ADR 2026-12.awwd uses. A tombstone holds ids and deadlines only, so the cost is
  rows, not content.
- **`BackupTables.CARRIED`.** Without it, a phone restored from `identity.key` would re-open a re-served v1 or
  first-frame copy within the window, and the message would come back with a fresh first-view timer.

## The sender's copy and re-seals

- **Every outbound path builds content from the row through `MessageEntity.sealedContent`:** the send, the reset,
  restore, PQ re-root and pending-flush re-seals of `MeshManager.unackedToReseal`, the LoRa compact copies, and an
  edit's re-send of its original. For a timed row it always carries the row's own timer label. One re-seal without it
  would deliver an untimed copy under the original id, which the receiver keeps for good.
- **Leaving the screen is not leaving the phone.** The sender's copy leaves the screen at T, but its row stays,
  hidden, until every recipient has acked it or `RESEAL_WINDOW_MS` (24 h, counted from the first seal) has passed.
  The re-seal paths read it until then. Otherwise a 5-minute message on a mesh that takes hours would be gone before
  it lands, and a reset would have nothing to re-seal, so the message would be lost while the sender's screen showed
  it as sent.

## A timed message is never sealed as v1

- **A DM** whose ratchet cannot seal waits, as a seed or a ctl does, rather than falling back to v1.
- **A group message** is never demoted to v1. While any member is ineligible (GFS §5), the timed message waits.
  Most ineligibility is transient: a cleared prekey, or a distribution not yet acked.
- **A waiting message has a rule of its own:**
  - its bubble shows that it is waiting, and for whom;
  - its timer has not started, so it stays on the sender's screen;
  - after 24 h of waiting it becomes a send failure, "Not sent", which the sender retries or deletes;
  - until then, and until the sender acts, it is the sender's own unsent text, kept like a draft.

  A pre-ratchet member keeps a group's timed messages failing until that member upgrades or leaves. The composer says
  so before the first send.
- **Why, when the ratchet's own windows are already stated.** Ratchet keys never leave the phone, since a restore
  re-roots every session. The identity key travels in every backup, and a recorded v1 copy opens with it forever.

## Older builds, iOS and the capability bit

- **A capability bit** (the next free `CAP_`) says a phone honours all of this. ADR 2026-12.awwd sends edits with no
  bit because an older build shows a correction as a reply. An older build would keep a timed message for good, with
  nothing to say it did. It decodes the message as an ordinary one (`ignoreUnknownKeys` skips the label).
- **In a DM**, your timer is offered only when the peer's pinned profile carries the bit.
- **In a group**, it can always be set. While any roster member lacks the bit, the composer says how many members'
  Knit keeps your messages. Refusing the timer would keep more copies, not fewer.
- **knit-ios** sets the bit only when it mirrors the label, the clamp, the line, the sweep, the reply rules and the
  tombstones.

## Where it applies

- **DMs and groups** over every plane that carries them. The spool and custody carry the sealed frame unchanged.
- **Not the Nearby room or the commons.** They are public cleartext among strangers, which the edits and stories ADRs
  also left out.
- **Custody is unchanged.** Our own custody copy of an expired timed frame stays until custody's own rules drop it.
  Dropping it early on local state would split custody: the digest folds each phone's live set (ADR 006, ADR 010,
  ADR 2026-09.bts9).

## Backup, restore and sign-out

- **Backups.** A backup carries no timed message (`BackupTables` filters timed rows out). It does carry the tombstones
  and each chat's own timer. A restore starts every timed chat empty, with your timers kept.
- **Auto Backup.** It already excludes the database, its WAL and the key files (`backup_rules.xml`,
  `data_extraction_rules.xml`).
- **Sign-out** wipes the database (ADR 2026-09.ypcc).

## What was ruled out

- **A display rule alone**, as stories do. Every copy stays on both phones, which is not what was asked.
- **Slot keys in Keystore with the ratchet unchanged**, the first draft. The ratchet re-opens recorded copies anyway.
  Without rollback resistance, a deleted Keystore key is no more final than a deleted row. The draft also cost
  Keystore aliases that a peer could multiply, TEE work, and a key lifecycle of its own. Slot keys earn their cost
  only together with the next item.
- **Making the ratchet forget timed messages.** Timed traffic would get a lane of its own in each pair:
  - epochs that never carry untimed messages;
  - epoch private keys and group seeds wrapped under slot keys and destroyed at expiry;
  - no first frames of a session, no v1, and no group key re-sealed after expiry.

  This is the only design under which a recorded copy cannot be opened after T. It changes the ratchet's retention
  rules (`KEEP_NEWEST_LOCAL_EPOCHS`, GFS §9), likely the header, and knit-ios. It is crypto-owner work for an ADR of
  its own, and this one leaves room for it.
- **One timer per chat that any member can change**, as Signal has. It is a value every member writes, kept in
  agreement across a mesh where any phone can be offline. Two design rounds (2026-12-19) found a new way for members
  to split on it each time:
  - **First round:** a clamped stamp ranks a skewed clock differently on each phone; a removal is processed in
    different orders; a blocked member's change never reaches the blocker; a ctl lost in a reset is never re-sealed.
  - **Second round:** with `(version, setter)` re-asserted on chat frames, equal versions from two setters could not
    be told apart; re-seals put old timers beside current versions; a jump bound stranded a reinstalled phone for
    good; and a value adopted from an ordinary frame changed the timer with no line.

  Each split leaves some members sending untimed messages into a chat others see as disappearing. A timer each
  sender writes only for themselves has nothing to agree on.
- **Dropping expired frames from our own custody**: it splits custody (above).
- **Expiry from the sender's stamp**: a wrong clock would expire every message on arrival.
- **The sweep on `MeshService`'s two-alarm deadline**: both of its alarms only nudge a running service, so a stopped
  or killed one never swept.
- **A third party that forgets.** An Ephemerizer-style server needs a round trip to read, so it fails offline. Key
  shares scattered over peers, as Vanish did, fell to Sybils, and on a radio mesh anyone listening collects them.

## What it costs

- **Search.** Timed messages are not searchable.
- **Writes.** `secure_delete` adds write work to every delete in the database, custody's churn included. Measure FULL
  against FAST on a lab phone before choosing.
- **Bytes.** The label on every timed message: 2 to 5 bytes.
- **Schema.** A migration:
  - expiry, timer and first-shown time on messages;
  - a `timed_tombstones` table;
  - per chat, your own timer;
  - per chat and sender, the newest timer seen and its `(sentAt, id)`.
- **Strictness.** A group with a pre-ratchet member cannot send timed messages.
- **Mixed timers.** A group can mix timers. The chat shows which.

## What it does not cover

- **A recorded copy, opened with a phone's database after T.** This is the main limit, and the ADR says it plainly.
  It holds for the sender's database and the receiver's alike, and for an attachment's blob while custody carries it:
  - **The phone alone** holds its own custody copy until `sentAt + 24 h`, and can fetch a spool copy for up to 48 h.
  - **A copy recorded elsewhere** (by the spool operator, a carrier, or someone listening to the radio) opens while
    the key it was sealed against lives. In a quiet DM that is indefinitely, since the newest three epoch keys never
    retire. Otherwise it is up to 30 days, or about 35 days for a session's first frames.
  - **In a group**, it is until the sender's next epoch plus 48 h, which is indefinitely while the sender is quiet,
    and a member can ask for the seed again.
- **Anything read or copied before T.** That includes:
  - a screenshot (Block screenshots, ADR 2026-11.j8pf, stops only the casual one);
  - another camera;
  - the clipboard;
  - a saved file;
  - a forward into an untimed chat;
  - a modified client.
- **A phone seized before T**, kept off and read without letting Knit run.
- **A force-stopped Knit, or one an OEM keeps from starting in the background.** The alarm is cleared or held, and
  expired copies stay on disk until Knit next starts. The screen still hides them.
- **The flash beneath the file.** `secure_delete` clears the logical pages. The flash may keep old copies of them,
  encrypted under the database key, which stays live.
- **The sweep's lateness**, up to about 45 minutes, though the screen hides the message at T.
- **The sender's hidden copy.** A timed message not yet acked stays on the sender's phone until its acks or 24 h
  after its first seal. A waiting or failed message stays until the sender acts.
- **A quote from an older build more than 35 days after expiry**, which is stored.
- **Notifications already shown.** The system, a watch and any app that listens to notifications may keep the text.
- **The heap.** Decoded text lives in memory while in use.
- **Phones that don't honour it.** Older builds, and knit-ios before its mirror, keep timed messages. The composer
  says so.

## Still to decide

- The unread cap: how long an unread copy waits before it expires anyway (7 days proposed).
- Whether notifications for timed messages hide their text by default.
- Whether timed messages ride LoRa: the label costs 2 to 5 bytes of a fragment. Ask lora-owner.
- `secure_delete` FULL or FAST.

## Kept true by

Nothing is built, so these guards are owed with the code:

- **A classification of every table** as holding message content or not, test-pinned to the schema the way
  `BackupTables` is. It fails when a new table can hold a timed message's content and the sweep does not clear it.
  `pending_edits`, `edit_seen` and the reply columns are in it from the start.
- **`TimedSweepTest`:**
  - every store the classification names is empty after the sweep;
  - FTS never holds a timed body;
  - a held early edit goes at its own deadline;
  - a re-served frame of an expired message meets its tombstone at every gate named above, including another
    sender's frame under the same id;
  - a waiting message's timer has not started, and it turns into a send failure at 24 h.
- **`TimedClockTest`:** a forward and a backward wall-clock jump within a boot, a wound-back clock at a new boot, a
  process restart that is not a new boot, and the sweep's re-armed alarm.
- **A test on each `sealedContent` path:** a re-seal of a timed row carries its own timer and its body.
- **A `mesh/lab/` scenario ending in `assertConverged`:**
  - an older-build member's quoting reply lands before the timed original, and another after its expiry, and no
    snippet is stored;
  - a sender's timer changes between two messages that arrive in reverse order, and every phone draws one line, in
    the same place;
  - a timed message's expiry leaves custody's live set unchanged.
- **`RestoreLabTest`:** a timed group message is held in custody across a restore, and no row comes back.
- **Device recipes:**
  - **Mesh stopped.** Stop the mesh and kill the process before a timed message expires. The row must be gone from
    the database within the stated bound, with Knit never opened.
  - **Reset after the sender's copy expired.**
    1. Pause the receiver.
    2. Send a timed DM with a 5-minute timer.
    3. After the sender's copy has left the screen, force a ratchet reset from the sender.
    4. Resume the receiver.

    It passes when the receiver shows the message with its timer, never as an untimed copy.
- **`GoldenVectorTest`** pins the new label, and the iOS vectors follow it (`vectors/README.md`).
