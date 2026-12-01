# Filing issues

Issues live on the GitLab project (`origin`, `knit/knit-next`); `glab` is the client. Every issue an agent
files uses one template, `.gitlab/issue_templates/Agent.md`, so the backlog reads as one format. The human
templates beside it (`Bug.md`, `Feature.md`) are for people filing from the web UI. The one exception is an
ADR issue (see [ADR issues](#adr-issues)).

## Before you file

- **Search first.** `glab issue list --all --search '<Component>'`. If an open issue covers it, add a
  comment with the new evidence instead of a second issue.
- **Wire-break-only fixes** still get an issue, and the item is also parked in `docs/NEXT_WIRE_BREAK.md`
  (`rules/mesh.md`).
- **The iOS half** of a cross-platform finding is filed on knit-ios by that repo's session, never from here.

## The shape

- **Title:** `<area>/<Component>: <what goes wrong, as one plain sentence>`. The behaviour, never the fix.
- **Headings,** verbatim and in order: `## What happens`, `## Evidence`, `## In the field` (optional),
  `## Options`, `## Test`. Delete an optional section rather than leaving it empty; don't rename, merge or
  add sections ("Seen on the lab", "Directions", "Suggested fix" are all `Evidence` or `Options`).
- **Labels:** exactly one of `bug` / `enhancement` / `task`, the area label (`mesh`, `ui`, `testing`, `ci`,
  `deployment`, …), then any of `reliability`, `performance`, `security`, `minor`, `needs verification`.
  Use only labels that exist (`glab label list`); never create one.
- **Prose:** plain declarative sentences, absolute dates, code references a reader can open
  (`File.kt:123`, `Class.member`, ADR ids). Strip the template's `<!-- -->` guidance from the body.

## Filing it

Write the body to a file in the scratchpad with the Write tool (a prose heredoc in Bash trips the prose
hook), then:

```sh
glab issue create --title '<area>/<Component>: …' --label bug,mesh \
  --description-file <scratchpad>/issue.md --yes
```

Report the issue number back. A later fix's commit and ADR cite it as `#NN`.

## ADR issues

An ADR issue makes a decision visible and collects comment on it. The ADR file stays the record; the issue
is the discussion. It is opened on GitHub (`getknit/knit`) by default, since that is where outside readers
are, and on GitLab only when the maintainer asks.

- **When:** only when the maintainer asks for one, typically for an ADR that lands with `Status: Proposed`. Never
  for an ADR that records a security fix not yet shipped on both platforms: it waits until Android and iOS have
  both released the fix.
- **Template:** `.github/ISSUE_TEMPLATE/proposed_adr.yml` on GitHub, `.gitlab/issue_templates/ADR.md` on
  GitLab. Both use the same `###` headings in the same order. A body filed through `gh` copies those headings
  as the form renders them, with `_No response_` under an optional field left empty.
- **Title:** `[ADR <id>]: <the ADR's title>`, e.g. `[ADR 2026-11.spw6]: knit-dist is readied to rotate in
  place to an offline P-384 key`.
- **Labels:** `adr` and the `Decision` issue type on GitHub (`gh issue create --label adr --type Decision`),
  the `Decision` label on GitLab, and no kind label (`bug`, `enhancement`, `task`). The `adr` label keeps the
  issue out of `stale.yml`'s 90-day sweep, and `triage.yml` reads only its title and ticked boxes.
- **Body:** a summary, not a copy of the ADR, with the file linked on `main`. The open questions go under
  `Feedback wanted`.
- **Link both ways:** add `Discussion: getknit/knit#NN` (or `#NN` on GitLab) to the ADR's Status paragraph.
  When the status changes, comment with the outcome and close the issue: `completed` for Accepted,
  `not planned` for Rejected.
- **Outside issues:** the form applies `adr` for any author, and `adr` exempts an issue from the stale sweep. A
  proposal or comment from outside that no ADR takes up has no status to close it, so remove `adr` from it (or
  close it as `declined`) rather than leave it open for good.
