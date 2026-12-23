---
id: "2026-12.awwd"
slug: an-edit-is-a-numbered-reply-that-replaces-the-message-it-quotes
title: "an edit is a numbered reply that replaces the message it quotes"
date: 2026-12-08
topics: [messages, wire, crypto, convergence]
---

# ADR 2026-12.awwd — an edit is a numbered reply that replaces the message it quotes

Status: Accepted (2026-12-08; sending on in every build from 2.15.0, the 2026-12-23 amendment; receiving always on)

**What was observed.** A sent message could not be changed. A typo took a second message, and a local delete
changed only the sender's phone. The maintainer asked for Signal's edit:

- the author edits their own message;
- every phone shows the new text in place, marked Edited;
- the details screen shows when it was last edited.

The scope was set on 2026-12-08:

- DMs and groups only. The Nearby room is public cleartext, the commons would need a spool clause, and a bridged
  board's post carries no id we control.
- 24 hours and 10 edits per message, as Signal does.
- The latest text only, with no history on any phone.
- No capability bit. An older build must get the correction as an ordinary message.

**What changed.** An edit is an ordinary sealed `chat` frame. Its `MessageContent` holds four things:

- `ctl = null`;
- the new `body`, `styles`, `mentions`, `lang` and `reads`;
- `replyTo` naming the original, with an empty author and snippet;
- a new nullable `ed`, the author's edit number for that message, counted from 1: named key `"ed"`, and label 22
  in `MessageContentV2`.

`ed` costs 2 bytes up to the 23rd edit. A message that is not an edit encodes byte-identically to before.

How each build reads the frame:

- **A build with this change** reads `ed` from the decrypted plaintext only, never from `ChatContent`. It applies
  the frame to the original and stores no row.
- **An older Android build, knit-ios before its mirror, and a pre-ratchet v1 peer** do not know `ed`. Each stores an
  ordinary message that replies to the original, so the correction lands quoting what it corrects.

Custody and the spool are unchanged, because a sealed `chat` frame is already custodial
(`FrameType.isCustodial`, ADR 018's argument).

Three alternatives were rejected:

- **A new ctl** (`CTL_EDIT = 15`) is a silent no-op on every older build, so they would never see the fix, and the
  LoRa compact door refuses unknown ctls.
- **`ed` as the 16-byte target id with no `replyTo`** is 18 bytes, but an older build would show the correction as
  an unexplained duplicate.
- **A capability bit** gating the Edit action would hide the action in any group that has one older member.

An edit is admitted only when every one of these holds:

- the original's sender is the edit's sender;
- the original sits in the conversation the edit was sealed in;
- the original is somebody's own words (`KIND_NORMAL`, no `originNode`), not blank, and not a `geo:` position;
- the new body is not blank, not a `geo:` position, and carries no attachment, thumb or video;
- in a group, the sender is a roster or departed member (the `reactsIn` rule);
- `ed` is between 1 and 10.

Two rules keep phones from diverging:

- **Ordering:** the stored edit wins on `(ed, raw sentAt, edit id)`.
- **Time bound:** the edit must arrive while `now ≤ original.arrivedAt + 24 h + 48 h + MAX_FUTURE_SKEW_MS`. Both ends
  are on the receiver's clock, and custody (24 h) plus the spool (48 h) always deliver an honest edit inside it.

This is the one exception to ADR 2026-09.gdhp. The order compares the author's raw stamps, and `clampFuture`
bounds only the shown "Edited" time. A clamped stamp depends on when each phone heard the frame, so two phones
could keep different edits for good. Edits close after 24 hours, so nothing would heal it. The clamp's own concern,
a far-future value freezing a row, cannot reach anyone else's words: only the author writes, and only to their own
message, and at most ten times.

How the frame is applied and re-sent:

- **Commit.** The edit applies inside each door's own commit, beside its ctl arm: the DM ratchet's `commit`, the
  group commit, one write transaction on v1, and the LoRa compact door's transaction. That way the chain step, the
  inline acks and the `lora_direct_seen` mark land with it.
- **Early edits.** An edit that lands before its original waits in `pending_edits`, with its moderation verdict, and
  folds in when the original's row is written.
- **Acks.** The receiver acks an applied or held edit by its id.
- **Re-sends.** The sender re-sends an unacked current edit, under the same id and stamp, on every path that
  re-seals unacked DMs (reset, restore, pq re-root, the pending flush). An edit lost to a root change would
  otherwise never arrive.
- **Dedup.** `edit_seen` remembers every edit id per sender for 48 h, so a re-served copy is not opened again.
- **The original stays plain.** `MessageEntity.sealedContent` never sets `ed`, so a re-send of the original under
  its own id is an ordinary message carrying the current text.

What an edit does to the rest of the app:

- **Moderation.** The edit's text is screened again, and the stored translation is cleared.
- **Reveal.** A reveal the reader gave applies to the text they saw, so the reveal is keyed on the row and its edit.
- **Quotes of the edited message.** An edit rewrites no quote, as in Signal: a reply keeps the words it answered.
  A quote judged after the edit verifies as ever when it names the original's words now; when it names words the
  original no longer has, it keeps the reply's own snapshot, screened on arrival as an unverified quote is, under
  `MessageEntity.REPLY_CLAIMED`, and the card says it was quoted before the message was edited. A quote card whose
  original is in the loaded window and was edited says so. This was the maintainer's choice on 2026-12-08, over
  rebuilding other people's quotes from the new words: a rebuilt quote could put a reply under words it never
  answered.
- **Notifications.** An edit replaces a message's notification line only if the line is still showing. It obeys the
  same hide rules as the first post, and never alerts.

**What it costs.**

- **The original is not erased.** It stays on older builds, which show the correction beside it, and its sealed
  frame stays in custody for its lifetime. An edit is not an unsend (`docs/NEXT_WIRE_BREAK.md` item 15).
- **Custody.** Each edit is a custodial frame under the author's quota.
- **Dropped edits.** `pending_edits` and `edit_seen` are bounded. Under a flood from strangers, a held edit can be
  evicted, which is counted under its own `DropReason`. Contacts' entries go last.
- **Edits from departed members.** A departed member can still edit their old group messages until they are rekeyed
  out (#364).
- **A claimed quote is the replier's word.** Only for an edited original, whose earlier words this phone no longer
  holds to check against: a modified client can put any words in such a quote, screened and labelled as quoted before
  the edit. An original never edited still rebuilds every quote (ADR 2026-10.gpa3), so the door opens no wider than
  the edits themselves. That includes a quote of the reader's own edited message: it reads "You" over the replier's
  words, labelled as quoted before the edit, where ADR 2026-10.gpa3 would show an unchecked quote of ours as
  unavailable. Honest replies to a message we edited are the common case, so they are shown, and the label is what
  marks them. Words an author took back live on in replies that quoted them, as they do in Signal.

Guards:

- `EditRulesTest`;
- `MessageContentV2Test` (a message that is not an edit is byte-identical);
- the `GoldenVectorTest` edit vectors;
- `MessageContentTest` (`sealedContent` never sets `ed`);
- `QuoteCheckTest` and `QuoteVerifierTest` (a quote of an edited original's earlier words is claimed, never rebuilt);
- `InboundPipelineTest`'s edit block;
- `mesh/lab/EditLabTest`, which covers edit before original, reversed edits, an author clock an hour ahead, a reset
  before delivery, the LoRa compact copy, and fork cases; each ends in `assertConverged`.

## Amendment 2026-12-23: sending ships in 2.15.0

2.15.0-alpha.1 and 2.15.0 carried sending through `gradle.properties`. The maintainer asked for it on for good, so
`messageEdits` now defaults to true in every build type in `app/build.gradle.kts`, where F-Droid's -P-free rebuild
reads it. The slim APK keeps it, as 2.15.0's did: it packages nothing. `-PmessageEdits=false` still turns it off.
