# Specification Quality Checklist: Read-Only Beads Issue List

**Purpose**: Validate specification completeness and quality before proceeding to planning
**Created**: 2026-08-13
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

Validation ran in two iterations. Findings and resolutions:

**Iteration 1 — one failure**

- *Success criteria are measurable*: **FAIL**. SC-002 read "renders a usable,
  scrollable list within 2 seconds … and remains responsive to sort and filter
  actions." "Usable" and "responsive" are not measurable.
  **Fixed**: SC-002 now states "shows its first page of results within 2 seconds of
  selection, and a sort or filter action updates the list within 2 seconds."

**Iteration 2 — all items pass.**

**Judgment calls recorded rather than flagged as failures:**

- **`bd`, `bin/monocle`, `.beads/`, Chrome, and JSON are named throughout.** These are
  the product surface the user specified, not implementation choices — Monocle is a
  viewer *for `bd`*, and the launcher command is itself a deliverable. No language,
  framework, library, or internal structure appears in the requirements. The one
  implementation-adjacent note (reuse of `thread`'s grid component) is confined to
  Assumptions, where it belongs.
- **"Non-technical stakeholders" is read as "not requiring knowledge of Monocle's
  internals."** The audience is a developer using a developer tool; a spec that avoided
  the word `bd` would be less clear, not more.
- **FR-004 (no caching of issue data)** looks like an implementation constraint but is
  the mechanism behind SC-007 (external edits visible on next view) and is mandated by
  Principle I of the project constitution. Kept as stated behavior.

**Author revisions — 2026-08-13, second pass:**

1. **FR-003 relaxed.** It had bound the displayed set to `bd list`'s output. The author
   intends Monocle to apply its own filtering, ordering, and field choice, with `bd
   list` as a starting default. FR-003 now asserts only **no silent exclusion**; SC-006,
   the US1 independent test, and the US4 independent test were rewritten to match, since
   all three tested the old contract.
2. **US3 is a split panel, not a page.** List on the left, detail on the right, plus
   open-full-page-in-a-new-tab. Rewrote the story (9 scenarios), FR-028/031/032/033,
   added FR-034 (dismiss) and renumbered read-only to FR-036. SC-008 became "five issues
   at one interaction each" — the measurable form of what a side panel buys.
3. **Labels shown as badges** (FR-002a), added to the default columns, to the US1
   scenario, and to the FR-022 filter dimensions. `bd` calls these **labels**; `bd tag`
   is an alias that adds one.
4. **Default browser, not Chrome** (FR-018, FR-020, Assumptions), at the author's
   revision of the original request.
5. **Field inventory added** under Key Entities, measured rather than assumed.
6. **One status-aware date column** replaces `updated_at` in the defaults (FR-002b,
   FR-002c, FR-021a): closed → `closed_at`, started → `started_at`, else `created_at`.
   Driven by measurement across all 869 issues in `../thread`: `updated_at` sits within
   a minute of `closed_at` for 835 of 850 closed issues, so it was buying a column's
   width for ~10 informative rows. Two consequences captured as requirements — each
   cell must name its event (the column mixes three fields), and this sort cannot be
   delegated to `bd list --sort`, which has no `started` and no computed key.
   `due_at`/`defer_until` recorded as a known gap: modelled by `bd`, unused in every
   workspace on hand, and the spec's weakest assumption.

**Clarification session — 2026-08-13 (4 questions, all answered):**

Two of the five candidate questions were answered by measurement instead of being
asked — `bd` latency and payload size, and the absence of an offset flag — which
sharpened the remaining ones rather than spending quota on them.

1. **Query delegation** (FR-024a/b/c, SC-002 baseline). `bd list` has `--limit` but no
   offset, so page *N* costs `--limit N×size` with the leading rows discarded. Nearly
   every FR-022 filter already exists as a `bd` flag; only the FR-021a date sort needs
   the full set. Measured: delegated ~0.07s vs full fetch ~0.55s / 2.4 MB.
2. **Keyboard navigation** (FR-037–039, US3 scenarios 10–11, SC-008).
3. **Timeout and in-flight feedback** (FR-005a/b/c, SC-005, two edge cases). 10s kill,
   busy indicator after ~300ms via CSS on the declarative in-flight state.
4. **Workspace path identity** (FR-015a/b, FR-017, US5 scenario 4, two edge cases).
   Canonical path is identity; the display label is presentation.

**Contradiction found and fixed during validation.** FR-039 initially declared keyboard
handling "the one sanctioned JS glue item", which contradicted FR-033 — URL sync needs
`pushState` mirroring, since the declarative layer has no history primitive. FR-039 now
sanctions exactly two items, both of which `docs/ui-conventions.md` §6 already names as
legitimate glue.

**Scope decision — resolved 2026-08-13:**

The description listed "drill down, sorting, filtering, and CRUD type activities" and
then said "this first step should be a read only view of `bd list`." The line is
**reads in, writes out**. The first draft additionally deferred the single-issue detail
view; the author confirmed drill-down belongs in this feature, so it is now **US3
(P3)**, with FR-028–FR-035, SC-008, SC-009, and four new edge cases. Register-a-
workspace moved to US5 (P5) — a once-per-project action ranks below reading an issue
and below sort/filter on an 869-issue workspace. Only CRUD and Markdown rendering
remain out of scope.

Re-validated after the change: all items still pass. FR numbering is stable rather than
monotonic by position — the US3 group was appended as FR-028+ so existing numbers did
not shift.
