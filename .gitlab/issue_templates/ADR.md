<!--
Architecture decision record (ADR) issue for Knit: a proposed ADR opened for comment, feedback on an
accepted one, or a new proposal (rules: .agents/rules/issues.md). The record is the file in
.agents/memory/decisions/; this issue is where it is discussed. Mirrors GitHub's
.github/ISSUE_TEMPLATE/proposed_adr.yml: keep the headings and the compatibility boxes the same in both.

Title: `[ADR <id>]: <the decision, stated as a claim>`, e.g.
"[ADR 2026-11.spw6]: knit-dist is readied to rotate in place to an offline P-384 key". A new proposal
with no id yet: `[ADR]: <claim>`.

Delete a section marked optional rather than leaving it empty. Once filed, add `Discussion: #NN` to the
ADR's Status paragraph. When the status changes (Accepted, Rejected, Superseded), comment with the
outcome and close the issue.
-->

### What this issue is for

<!-- One of: A proposed ADR, open for comment / Feedback on an accepted ADR / A new proposal (no ADR yet) -->

### ADR

<!--
The id as the ADR's heading spells it (`2026-11.spw6`, or a legacy number such as `014`) and a link to its
file on main. A new proposal leaves this empty: the maintainer mints an id if it is taken up.
-->

### Decision

<!--
What Knit will do, in one or two sentences, stated as a claim. Feedback on an existing ADR quotes the part
it is about.
-->

### Context

<!--
Why this needs deciding now: what was observed, and what it was mistaken for. Numbers where there are
numbers, with how they were measured, and absolute dates. When the ADR is already written, a short summary
is enough; its file has the rest. Feedback says what the ADR does not account for, and the evidence.
-->

### Alternatives considered

<!--
Optional. Other ways to decide this, including the one a reader would reach for first, and why each does
not work here.
-->

### Consequences and limits

<!--
Optional. What it costs and who pays: people who must reinstall, re-pair or update; peers on older
versions; battery, airtime or storage. What it does not cover. The test, gate or check that will keep it
true.
-->

### Compatibility

<!-- Tick any that apply (docs/WIRE_COMPAT.md, docs/ARCHITECTURE.md). -->

- [ ] Changes the CBOR wire format
- [ ] Changes store-and-forward custody / convergence
- [ ] Changes the end-to-end crypto envelope or key handling
- [ ] Changes release signing or distribution (Google Play, F-Droid, peer updates)
- [ ] Changes data stored on the phone, or needs a migration
- [ ] Supersedes or amends an existing ADR
- [ ] None of the above / not sure

### Feedback wanted

<!-- Optional. The open questions, and who could answer them. Add the date a decision is expected, if there is one. -->

### Related

<!-- Optional. Other ADRs, issues and merge requests, and outside references such as specs, papers and upstream bugs. -->

/label ~Decision
