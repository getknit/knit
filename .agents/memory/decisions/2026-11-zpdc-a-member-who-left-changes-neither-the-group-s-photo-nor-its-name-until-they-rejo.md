---
id: "2026-11.zpdc"
slug: a-member-who-left-changes-neither-the-group-s-photo-nor-its-name-until-they-rejo
title: "A member who left changes neither the group's photo nor its name until they rejoin"
date: 2026-11-26
topics: [groups]
---

# ADR 2026-11.zpdc — A member who left changes neither the group's photo nor its name until they rejoin

Status: Accepted (2026-11-26; `InboundPipeline.reconcileGroup`, `groupPhotoDecision`'s `senderCurrent`). Fixes
knit-next #363, paired with knit-ios #62. Amends ADR 2026-09.nxcq (the photo rule), ADR 2026-09.v6fu (the founding
set and what a departed member's frames still do) and ADR 2026-09.mjaj (the seed's roster). No wire byte, schema,
capability or vector moves.

**What was observed.** knit-next #363. A group frame passes `vetRoster` when its sender is in the founding set, so a
member's frames from before their leave still deliver (ADR 2026-09.v6fu). The reconcile then decided that frame's
`name`, `photoHash` and `photoUpdatedAt` exactly as it decided a current member's. So the name and the decided photo
could change on the word of someone the roster showed as gone, and the rename and photo lines named them.

**What changed.** The name and the photo follow the sender's **standing** on the roster the frame leaves us with:

- **Current** when the sender is among the members `acceptedRoster` returns. With a row, that is "not in our
  tombstones, or rejoined by this very frame" (`rejoinBy`, unchanged). At first sight it is always true: the frame's
  whole founding set is the roster, and a phone with no row has heard no leave. The frame's own `departed` list plays
  no part; it stays arithmetic for the founding set and is never merged into our tombstones.
- **Not current**, the frame is reconciled as if its `GroupInfo` carried no `name`, no `photoHash` and no
  `photoUpdatedAt`. The stored name and `nameUpdatedAt` stay, as do the decided photo, its clock and `photoShownHash`;
  no rename or photo line is written, and no blob is wanted for the frame's own photo hash. The held decided photo's
  pull behaves as it does for any frame that names no photo: re-armed while it is not shown yet (ADR 2026-09.nxcq).

Everything else about the frame is unchanged: it is accepted, its chat, reaction or seed is delivered or refused as
before, and custody carries it as before. So are the rejoin rule and its line, the leave rule, `createdBy`, `photoWins`
and its tie rule, and `clampFuture`.

**Where it runs.** Inside `reconcileGroup`, the one door every roster passes, never in a handler: `handleGroupUpdate`,
`handleChat` (a chat frame carries the roster, and so do sealed reactions and scope configs riding chat frames) and
`pinRosterFromSeed` all reach it. The seed matters: `GroupKeyPayload.group` carries the name (`toFoundingInfo`), and a
departed sender's re-served pre-leave seed runs `reconcileGroup` (ADR 2026-09.mjaj), so it is held to the same rule.

The alternatives:

- **Refuse the frame.** A departed member's pre-leave frames would stop delivering, and the founding check is what
  keeps a frame omitting us from starving us out. Only the name and the photo are in question, so only they change.
- **Check in each handler.** Three entry paths, one of them a ctl DM, and the next one added would skip it.
- **Read the frame's own `departed` list.** No honest frame lists its sender there, and such a check would add a
  rule without closing the limit below.

**What it costs.**

- **An earlier change can still travel.** A phone that hasn't heard the leave still takes the change, and the
  members' own frames repeat what their phones decided (ADR 2026-09.nxcq's limit; knit-ios ADR 2026-11.ra3t). Older
  Android builds do the same until they update. The full fix is `docs/NEXT_WIRE_BREAK.md` item 11.
- **The held photo's re-arm counts the frame's sender toward acceptance as before** (`settleGroupPhotoBlobs`; knit-ios
  ADR 2026-11.ra3t, item 2). It wants only the photo the row already decided, never the frame's own.
- **A genuine pre-leave rename or photo that arrives only after the leave is skipped** on that phone. It lands with
  the next group frame any current member sends, since every frame re-asserts the name and the decided photo. If
  nobody sends one, that phone stays behind.
- **A departed member can still rename the group or change its photo by rejoining** with their own newer frame, by
  design (ADR 2026-09.v6fu). The others then see a "rejoined" line, and the rejoin rekeys.
- **Nothing is undone.** A name or photo taken before the leave arrived stays.

**The trap for the next person.** The standing is read from the roster `acceptedRoster` returns, after the rejoin is
decided, never from the stored row or from the frame's `departed`: the stored row misses this frame's own rejoin, and
the frame's list is the sender's word.

Kept true by `InboundPipelineTest`'s leaver cases (`aDepartedMembersUpdateNamingANewPhotoChangesNothing`, the held photo's re-arm, the name, a
frame listing them that does not rejoin them, their group chat, a rejoining frame, a current member re-asserting the
departed member's pre-leave photo, and `aReServedPreLeaveSeedNamingTheGroupAnewLeavesTheName`), and by
`MaliciousForkLabTest.aMemberWhoLeftChangesNeitherTheGroupsPhotoNorItsName`, which ends in `assertConverged`.

## Companion change for knit-ios

knit-ios #62 on `fix/leaver-group-edits`: `GroupRoster.reconcile` computes the sender's standing (`current`) after
`vet`, from the members it returns, and when it is false reads the frame as carrying no name, no photo hash and no
photo clock, so `takenName`, `takePhoto` and `decidedPhoto` all stay empty. It runs on every path that reaches
`reconcile`: `handleGroupUpdate`, `handleGroupChat`, the seed DM and the start and hourly replay, where `keepsTies` is
unchanged. Its ADR records the same costs.
