---
id: "2026-12.tv8z"
slug: a-deleted-group-request-stays-deleted-until-a-contact-writes-in-it
title: "A deleted group request stays deleted until a contact writes in it"
date: 2026-12-30
topics: [contacts, crypto]
---

# ADR 2026-12.tv8z — A deleted group request stays deleted until a contact writes in it

Status: Accepted (2026-12-30). Resolves #386. Local to this phone: no wire, custody, relay or schema change.

**What was observed.** On the lab on 2026-12-04 a group request deleted from Message Requests on the Pixel 9 came back
each time. Delete dropped the group's row and remembered nothing, so the next frame carrying the roster was a first sight,
and `reconcileGroup` pinned the group again. No person has to do anything for that frame to arrive: every `CTL_GROUP_KEY`
carries the founding roster (ADR 2026-09.mjaj), and each member's phone sends its held root to every other member after
every restart, since `lastRootGossipVersion` is in memory. The inbox had no action that ended it, and Block is offered for
a DM alone.

**What changed.**

- **The record.** Message Requests' Delete on a group writes `(group id, when)` to `DeclinedGroupStore` (the
  `declined_groups` settings key: at most 32, the oldest forgotten, riding a backup), then drops the row with
  `GroupRepository.decline`. That order means a roster landing between the two finds the record.
- **The refusal.** `InboundPipeline.groupFrameRefused` refuses a declined group on first sight. Every roster goes through
  `reconcileGroup`, so a chat frame, a `groupupdate` and a seed's roster all meet it. A held row is never affected.
- **What brings the group back.** The user creating the same people's group, `SettingsStore.accept`, or a contact writing
  in it. The last matches ADR 009's rule that a known peer's post accepts a group. `DeclineGate` asks four things: the
  frame came through `handleChat`, its sender's own DM is accepted, its bounded `sentAt` is later than the decline, and it
  first reached this phone later than the decline. The lift is written after the commit and removes only the decline it
  read. `deliverGroupPost` then replays the group's own custody once, so the posts refused meanwhile appear with it.
- **Members only.** The gate's reads and its log line run only for a frame whose roster hashes to the group's id and names
  both us and the sender. Without that, anyone who had seen the id could make each frame scan the message table.
- **The arrival clock.** `sentAt` alone compares the contact's clock with ours. A contact running ten minutes fast, whose
  message was declined a minute after it came, has a stamp later than the decline, and custody re-enters that frame at
  every start and hourly heal, so the request would come back each hour. `forward_store.receivedAt` is our own clock and is
  written once. It decides nothing about custody.
- **The receive chains stay.** `GroupRepository.decline` keeps the members' group receive chains, which `delete` purges.
  A contact's seed is adopted and acked while the group is still a request, so their phone never sends it again and its DM
  index is spent. With the chain purged, the message that brings the group back would stay unreadable until its author had
  sent three. The 48 h sweep takes chains nobody uses, and no group frame is opened while no row is held.

**The alternatives.**

- **Tombstone the row (`left = true`), as Leave does.** The refusal exists already. But a group's id is the hash of its
  members, so the same people could never reach this user in a group again, contacts included, and nothing would say so.
- **Stop the senders** (persist `lastRootGossipVersion`). A seed re-send, a rename or a chat frame still re-creates the
  group, and a modified client ignores a rule kept on its side.
- **A Room table instead of settings.** It would close the race below at the cost of a migration.

**What it costs.**

- A frame already past the settings read when the user taps Delete can re-create the row once. Deleting it again works.
- The gate runs before anything is decrypted, so any `chat` group frame from a contact counts as writing: a reaction, an
  edit, and the group's `CTL_SCOPE_CONFIG`, which the app can send by itself from a phone homed off the default relay. No
  shipped phone is.
- A contact whose clock runs slow brings the group back later than they should. Their refused frames come from custody at
  the lift if it is within a day.
- What the user read before deleting the request is gone for good. The rows are deleted and the message keys spent, so a
  replay drops those posts as duplicates even after the group returns.
- A post custody never held, or evicted, counts as arriving when it comes again. A fast-clocked contact's old post can
  bring the group back once that way.
- The record outlives the deletion. The settings file is outside SQLCipher, and a group id is the hash of its members, so
  whoever can read the phone's files can confirm a guess at who was in a declined group, and when it was declined. The
  accepted and blocked sets are kept the same way. Signing out clears it.
- A declined group's authors get no ✓✓ from this phone and re-send their unacked seeds at their floor, as for a group we
  left. Those seeds park unopened (`PendingGroupKeys`), so a lift can open them from custody. Many declined groups' root
  gossip can fill the park's 64 slots and push out a live group's seed, which the first-sight custody replay recovers.
- A contact's first X3DH init that rides only a declined group's seed stays unopened until another DM of theirs commits.
- A `groupleave` heard while the group is declined finds no row, so a lift takes the leaver as a member until the next
  frame that proves otherwise.
- The 33rd decline forgets the first, and that group can come back.

Regression: `DeclinedGroupStoreTest`, `DeclineGateTest`, `InboundPipelineTest`'s declined-group cases, `DeclinedGroupLabTest`,
`MessageRequestsViewModelTest`.
