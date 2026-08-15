# Specification Quality Checklist: Bead Write Operations

**Purpose**: Validate specification completeness and quality before proceeding to planning
**Created**: 2026-08-15
**Feature**: [spec.md](../spec.md)

## Content Quality

- [x] No implementation details (languages, frameworks, APIs)
- [x] Focused on user value and business needs
- [x] Written for non-technical stakeholders
- [x] All mandatory sections completed

## Requirement Completeness

- [x] No [NEEDS CLARIFICATION] markers remain
- [x] Requirements are testable and unambiguous
- [x] Success criteria are measurable
- [x] Success criteria are technology-agnostic (no implementation details)
- [x] All acceptance scenarios are defined
- [x] Edge cases are identified
- [x] Scope is clearly bounded
- [x] Dependencies and assumptions identified

## Feature Readiness

- [x] All functional requirements have clear acceptance criteria
- [x] User scenarios cover primary flows
- [x] Feature meets measurable outcomes defined in Success Criteria
- [x] No implementation details leak into specification

## Notes

- Items marked incomplete require spec updates before `/speckit.clarify` or `/speckit.plan`

### Validation record (2026-08-15)

One issue was found and fixed on the review pass:

1. **Implementation leakage** — the first draft verified acceptance by naming the
   tracker's CLI commands (`bd show <id>`, `bd list`) in the Independent Test lines,
   in one edge case, and in SC-002. Rewritten as "confirm from outside Monocle" /
   "a concurrent reader of the tracker". The CLI is now named only in Dependencies,
   as the external capability this feature relies on.

Everything else passed as written. The requirement most at risk of being untestable —
"most/all fields" from the description — is pinned by the three-way field
classification in Key Entities → Issue plus SC-007, which makes "did we cover every
field?" a checkable question rather than a judgment.

Judgment calls the description delegated ("use your judgement") are recorded in
Assumptions rather than left as clarification markers, per the feature description's
explicit instruction. The two most likely to be revisited:

- **Owner is read-only** — the tracker's update interface exposes no way to set it.
- **Adding a label is out of scope** — only removal was requested; listed as the
  most likely follow-up.

### Revision 2 (2026-08-15) — close semantics and the assignee editor

Both changes came from the maintainer after the first draft; re-validated, all items
still pass.

1. **Closing now ends the session with the issue** — US3 rewritten and FR-020 through
   FR-028 replace the previous four. A close dismisses the panel (FR-022), refreshes the
   list preserving filter/sort/page (FR-023), and is announced in a message naming the
   issue (FR-024), because otherwise the user watches two things vanish with no
   explanation. Closing via the status dropdown behaves identically (FR-025). This makes
   closing the **only** write in the feature that re-fetches the list; the exception is
   stated in the edge cases and in Assumptions so it is not mistaken for a violation of
   FR-011. FR-024 onwards were renumbered by +5; no cross-reference was left stale.
2. **Assignee is an open-set editor**, not plain text — FR-016 split into FR-016 (title)
   and FR-016a (assignee), with FR-030 aligned for the create form. The workspace's
   existing assignees are offered as choices and a new value is typeable; a typed value
   is never rejected for being unseen.

### Revision 3 (2026-08-15) — labels are addable; suggestion lists resolved

Re-validated after both changes; all items still pass.

1. **Adding labels is now in scope** — US5 became "Add and remove labels" and the label
   requirements grew from four to nine (FR-035→FR-043; cross-cutting renumbered to
   FR-044→FR-046). The add editor is the same open-set shape as assignee, adding takes
   no confirmation while removing keeps it (only one of the two loses information), a
   duplicate add is a no-op rather than an error, and an issue with no labels still
   offers the affordance. The corresponding Out of Scope bullet was removed.
2. **The caching question raised against FR-016a is resolved without an exception**, via
   FR-016b and FR-016c. Suggestion lists are derived from the tracker when an editor is
   opened and never cached — the same thing feature 001 already does for its type,
   assignee, and label filter dropdowns, so Principle I.2 is satisfied as written. What
   is genuinely new is the *cost*: a suggestion list needs a workspace-wide read where
   the detail panel today needs one issue. FR-016b confines that read to the moment an
   editor opens, and FR-016c keeps the editor usable when it fails or is skipped, so the
   convenience can be dropped under load without dropping the feature. This is the
   requirement most worth re-examining during `/speckit.plan` against real timings.
3. **History was ruled out of scope** and filed as `monocle-4r7` with the verified
   findings on what `bd history` and `.beads/interactions.jsonl` can each report. Out of
   Scope now points at it.

### Revision 4 (2026-08-15) — closing asks why

Re-validated; all items still pass. US3 became "Close an issue, on the record" and its
requirements grew to FR-020→FR-030 (everything after renumbered by +2).

1. **The close control prompts for a reason, and the reason is required** (FR-021,
   FR-022). The prompt IS the confirmation — no second "are you sure?". Requiring
   non-blank text is evidence-driven rather than stylistic: the tracker stamps the
   literal `Closed` when no reason is given, which is indistinguishable from data while
   saying nothing, so a prompt that accepted a blank would be worse than no prompt.
   Recorded in Assumptions with the one-line reversal if that proves too strict.
2. **Closed is removed from the status dropdown** (FR-027) — the previous FR-025, which
   made both paths equivalent, was wrong on the facts. Measured against the tracker on
   2026-08-15: closing with a reason records it, closing without one records `Closed`,
   and setting the closed status through the update path records **no reason at all**.
   The two paths were never equivalent, so the dropdown path is gone and closing has one
   door. Reopening still runs through the dropdown, which offers every non-closed value.
3. **The cacheability question was split rather than waived** (FR-014a vs FR-016b). The
   status/type vocabulary may be cached — it is tracker *configuration*, which Principle
   I.2 already exempts alongside the workspace registry, so no exception is needed; it
   is keyed per workspace because custom statuses are per-workspace. Assignee and label
   suggestions may not be cached: they are derived from the issues and go stale the
   moment anyone assigns or labels anything, which is the staleness I.2 exists to
   prevent.

Requirement counts after this revision: 52 functional requirements, 10 success criteria,
5 user stories, 0 clarification markers.

### Clarification session (2026-08-15)

Five questions asked and answered via `/speckit.clarify`; all integrated. Re-validated
after each, all checklist items still pass. Requirements grew to 59 FRs / 11 SCs.

| # | Question | Answer | Landed in |
|---|---|---|---|
| 1 | Where do transient notices live? | Full-width region in the shell below the top nav, outside every morph target | FR-009a, FR-026, FR-035, Notice entity |
| 2 | Field changed underneath an open editor? | Detect on every field; refuse and show both values | FR-002a, FR-002b, SC-005a, US1/US2 scenarios, Assumptions (replaced) |
| 3 | Suggestion-list size threshold? | None — always attempt on editor open | FR-016c (reworded), FR-016d |
| 4 | Pencil always visible? | Hover **or** keyboard focus in the list; permanent in the panel | FR-010a, FR-010b, US1 scenario 8 |
| 5 | Multi-line paste into a single-line editor? | Collapse to spaces in the editor, visibly | FR-016e, FR-034, edge case (replaced) |

Answers 2 and 5 replaced earlier text rather than being appended to it: the
"no optimistic concurrency check" assumption was invalidated by Q2, and the "either
rejected or normalized" edge case was the undecided either/or that Q5 settled.

Three inconsistencies were fixed without needing a question: two stale FR
cross-references left by the earlier renumbering (Assumptions and one edge case pointed
at FR-022/023 rather than FR-024/025), FR-006 contradicting FR-005 (a commit-on-choice
chooser holds no uncommitted value to cancel), and the Key Entities "Label" line still
describing removal only.

Out of session scope but surfaced by it: the list's full-workspace fetch was measured
at 880 issues / 0.91s against 21 issues / 0.12s for the delegated default, with zero
missing ancestors. Filed as `monocle-ri0` — it does not block this spec, but it revises
the premise FR-016d rests on.

### Follow-up clarification (2026-08-15) — suggestion source

A sixth question was settled after the session: open-set suggestions draw from the
**full** issue set, every status included (FR-016e), with a recency window permitted as
a stated tuning lever rather than a silent narrowing (FR-016f). The single-line
normalization rule moved from FR-016e to FR-016g to make room; no reference was left
stale.

FR-016f records the distinction that drove it: narrowing a *suggestion* list is
acceptable because a suggestion never rejects a typed value (FR-016a), while narrowing a
*filter control* is not, because a control that omits a value in use produces an empty
result the user cannot explain. That second half is a constraint on `monocle-ri0`, not
on this spec.

### Note (2026-08-15) — `monocle-ri0` held

The split-path list fetch was measured, fully designed, and then **held** — a ~0.33s
win did not justify the schema coupling its vocabulary source needed. It is P3 with a
trigger (the list feeling slow in use) rather than a date.

This spec does not depend on it. FR-016d's earlier justification did lean on the list
render's cost; that clause was removed when FR-016f introduced the recency-window lever,
so FR-016d now stands on its own reasoning — the read is paid on an explicit user
action, and a time budget is the lever if it is ever felt.
