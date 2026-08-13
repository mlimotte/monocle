# Phase 0 — Research

Everything below was measured or read from source on **2026-08-13**, against
`bd` **1.0.3** and `../thread` (869 issues). Nothing here is recalled or assumed;
where a number appears, the command that produced it is named.

## Measured facts

### M1 — `bd` selects its workspace from the working directory

```bash
$ bd list --all --json -n 3 | jq -r '.[].id'         # in ~/projects/monocle
monocle-e85
$ (cd ~/projects/thread && bd list --all --json -n 3 | jq -r '.[].id')
thread-biuh.5  thread-biuh.4  thread-biuh.1
```

`bd context` confirms the mechanism: it resolves `beads dir` and `repo root` by walking
up from the cwd, then picks the Dolt database named there (`database: monocle`, served
at `127.0.0.1:3308` with `dolt.shared-server: true`).

**Consequence**: switching workspaces is `babashka.process` with a different `:dir`.
There is no connection to open, no client to reconfigure, no state to reset. A
`--db` flag exists but is unnecessary and would bypass `bd`'s own resolution.

### M2 — Latency and payload

| Invocation | Time | Payload |
|---|---|---|
| `bd list --json` (20 open issues) | 0.07s | small |
| `bd list --all --json -n 0` (869 issues) | **0.53–0.62s** | **2.4 MB** |
| `bd show <id> --long --json` | 0.06s | small |

### M3 — `bd list` has `--limit` but no offset

`bd list --help` offers `-n, --limit int` and no `--offset`/`--skip`. Page *N* is
therefore `--limit (N × page-size)` with the first `(N-1) × page-size` rows dropped
client-side (FR-024b).

### M4 — Almost every spec filter is already a `bd` flag

| Spec need (FR-022 / FR-021) | `bd list` flag | Semantics per `--help` |
|---|---|---|
| status | `--status` | comma-separated for multiple |
| issue type | `--type` | plus `--exclude-type` |
| priority | `--priority`, `--priority-min/max` | 0–4, 0 = highest |
| assignee | `--assignee`, `--no-assignee` | |
| label | `--label` (**AND**, must have all) / `--label-any` (**OR**) | both exist |
| title text | `--title-contains` | **case-insensitive** |
| sort | `--sort` | priority, created, updated, closed, status, id, title, type, assignee |
| direction | `-r, --reverse` | |
| include closed | `--all` | default excludes closed |

The **only** spec-required ordering `bd` cannot express is the status-aware date sort
(FR-002b/FR-021a) — there is no `started` sort key and no computed column.

### M5 — Field shapes

24 distinct keys across `bd list --json` for the whole workspace; **`bd` omits empty
fields entirely**, so every issue carries a different subset. Date population:

| Field | Populated | |
|---|---|---|
| `created_at` | 869/869 | always present — the safe fallback |
| `updated_at` | 869/869 | always present |
| `closed_at` | 850/850 closed | zero exceptions |
| `started_at` | 440, but **2 still open** | `closed_at` wins for the other 438 |

`updated_at` is within 60s of `closed_at` for **835 of 850** closed issues — the
measurement that removed it from the default columns.

`labels` is a plain string array (`["panel-fix"]`). Heaviest use in `../thread`:
`US1` 53, `foundational` 52, `US2` 28, `setup` 28, `feature-006` 13.

### M6 — `bd list` and `bd show --long` are not nested

- `bd list --json` has the roll-up counts (`comment_count`, `dependency_count`,
  `dependent_count`) and `estimated_minutes`.
- `bd show <id> --long --json` has **`dependents`** (reverse deps), which `list` never
  reports, and expands `dependencies`/`dependents` into **full records** — each
  carrying its own `description`, `notes`, `close_reason`, and a `dependency_type`
  (`parent-child`, `blocks`). It drops the roll-up counts.
- Plain `bd show --json` (no `--long`) silently omits `acceptance_criteria`, `labels`,
  `parent`, `started_at`, `close_reason`, `closed_at`. **`--long` is mandatory.**
- `bd comments <id> --json` returned `[]` for every issue sampled; the shape of a
  populated response is **unverified** (see Open question O1).

### M7 — Datastar's in-flight primitive

`data-indicator:fetching` sets a signal true for the duration of a request
(data-star.dev/guide/backend_requests). Combined with `data-class:loading="$fetching"`
and a CSS `transition-delay`, FR-005b's "~300ms then show" is achievable at ladder
rungs (c)+(d) with **no** JS. Note the v1.0 colon syntax — the dash form fails silently
(`ui-conventions.md` §8).

### M8 — What is reusable from `thread.office.grid` (600 lines)

| Function | Verdict |
|---|---|
| `render-grid`, `read-cell`, `col-header` | **Port** — the read-only rendering core |
| `sort-header`, `filter-form`, `pagination`, `paginate` | **Port** — controls and slicing |
| `view-shell`, `query-string`, `signal-query-js`, `fetch-js`, `grid-url` | **Port** — position-independent view state, URL-encoded |
| `norm-blank`, `truncate` | **Port** — trivial helpers |
| `editor-cell`, `enum-select`, `count-expr`, `escape-expr`, `*-sig`, `parse-*-sig` | **Drop** — editing machinery |
| `signal-cells`, `cell-tx-op`, `conflicted-cells`, `clear-signals-patch`, `reseed-origs-patch`, `save!` | **Drop** — Datomic transaction pipeline |

The ported subset has no Datomic dependency: `datomic.client.api` and `thread.domain`
are required only by the dropped half. `office-grid.js` (129 lines) contributes items
1 (keyboard) and 2 (URL sync); item 3 (`beforeunload` dirty guard) is editing-only and
is dropped.

### M9 — The issue graph is a real three-level tree, and `bd`'s JSON is flat

Measured across the full `../thread` set (872 issues at time of measurement):

| | Count |
|---|---|
| Total issues | 872 |
| Roots (no `parent`) | **312** |
| Depth 1 | 277 |
| Depth 2 | **283** |
| Distinct parents | 115 |
| Largest sibling group | 16 |
| Orphans in a full fetch (parent id not present) | **0** |

Depth was computed by walking the real `parent` chain, not by counting dots in ids.

Three findings that constrain the design:

1. **`bd list --json` is flat regardless of `--tree`.** The `--tree` / `--pretty` flags
   affect only human-readable output; the JSON has no `children` key and an identical
   24-key shape with `--tree`, `--flat`, or neither. Monocle must assemble the tree.
2. **`--parent` takes exactly one id.** `--parent "thread-biuh,thread-1yxe"` returns an
   empty array — no error, just nothing. Fetching a page's children therefore costs one
   invocation *per parent*: ~40 × 0.07s ≈ 2.8s for a 40-root page. Untenable.
3. **`--no-parent` returns exactly the 312 roots**, so the *root* page is delegable —
   but its descendants are not, which is what kills delegation overall.

### M10 — `--format` Go templates produced no output (unverified)

`bd list --format '{{.ID}}|{{.Title}}'` and `--format '{{.}}'` both emitted only the
"Showing N issues" notice and no rows, across several field-name spellings. Whether the
field names are simply wrong or template output is broken in 1.0.3 was not determined —
investigation stopped after three attempts.

**Why it mattered**: a template could have emitted only the ~8 fields the list needs,
cutting the 2.4 MB payload by an order of magnitude and making the full fetch cheap.
**Left as a known optimization to revisit** — it would meaningfully improve M2's
numbers, but nothing depends on it.

## Design decisions

### D1 — *(superseded by D11)* `bd` as the query engine

**Originally decided.** Build `bd list` flags from the view params (M4) and delegate
filtering, sorting, and limiting; fall back to a full fetch only for the status-aware
date sort. This was the answer to clarification Q1 and rested on the 0.07s vs 0.55s gap
in M2.

**Superseded** by D11 once hierarchical display entered scope. The reasoning was sound
for a flat list and is retained here because it explains why the delegation machinery
was specified, and because it becomes live again if the list ever offers a flat mode.

**What survives**: `bd`'s flag semantics remain the authoritative *definition* of every
filter Monocle offers (FR-024c) — `--label` AND vs `--label-any` OR, case-insensitive
`--title-contains`, priority 0 highest. Monocle now implements those semantics rather
than delegating to them, and must match them.

### D2 — Clicking a row fetches only the panel

**Decision.** A row click `@get`s `/panel?issue=<id>` and morphs **only** `#issue-panel`.
The list is not re-rendered. The selected-row marker is a `data-class` expression on
each row comparing the row's id to the single `$gissue` signal.

**Rationale.** Directly satisfies FR-028 ("without reloading or repositioning the
list") by construction rather than by hoping a morph preserves scroll, and costs one
`bd show` (0.06s) instead of an additional `bd list`. SC-008's "one interaction each"
becomes cheap.

**Constitution check.** One attribute per row, **zero** additional signals per row —
Principle IV.2 prohibits a signal count that grows with the data, not an attribute
count. The signal set stays fixed at 10 regardless of row count.

**Security.** The row id is interpolated into a JS expression, so it goes through
`cheshire/generate-string` (Principle VI), never raw string concatenation.

**Alternative rejected.** Re-render list + panel together (both are top-level elements
in one `html-fragment` response, which `web/datastar.clj` already supports). Simpler to
reason about, but pays a `bd list` per row click and risks scroll displacement.

### D3 — Workspace switching is a working directory

**Decision.** `beads.client/run` takes the workspace's canonical path as `:dir`
(M1). No per-workspace component, no connection pool, no cached handle.

**Rationale.** It is what `bd` already does; anything else re-implements its
resolution and would drift from it.

### D4 — Canonical path is identity, label is presentation

**Decision.** On submission: expand `~` (Java does not do this — `System/getProperty
"user.home"`), then `java.nio.file.Path/toRealPath`, which makes the path absolute,
resolves symlinks, and normalizes separators in one call. Store the result. Compare
canonical paths for duplicate detection (FR-017).

**Rationale.** `toRealPath` throws if the path does not exist, which doubles as part of
FR-016's validation — but the error must be distinguished from "exists but has no
`.beads/`" so the message names the right failed check.

**Cost.** macOS canonicalizes `/var` to `/private/var`; the selector therefore shows
the display label (FR-015b), and the canonical path is inspectable but not primary.

### D5 — Two morph targets, one shell

**Decision.** `#issue-grid` and `#issue-panel` are sibling morph targets inside a
shell that owns the view-state signals and is never itself morphed.

| Element | Rendered by | Fetched from |
|---|---|---|
| shell (signals, nav) | `views/list-page` | full page load only |
| `#issue-grid` | `grid/render-grid` | `GET /grid?…` |
| `#issue-panel` | `issue-panel/render` | `GET /panel?issue=…` |

Both fragment endpoints return the output of the **same function** the full page
embeds (Principle V shared-renderer invariant).

**Why the shell must be outside both**: `ui-conventions.md` §3 — a control inside a
morph target with a baked-in query string freezes after the first morph. The signals
live above, and every control reads them live.

### D6 — The status-aware date column

**Decision.** A pure function `issue → {:event :closed|:started|:created, :at inst}`
applied at render time; the cell renders `"<event> <relative>"` with the absolute
timestamp on the element's `title`. Fall back down the chain when a date is missing
(FR-002c).

**Sorting** it forces the full-set path (D1) because no `bd` sort key matches.
Given M5 (only 2 of 869 issues take the `started` branch), this sort is rare in
practice — the cost lands where it is least often paid.

### D7 — The port converts inline styles to classes

**Decision.** `thread.office.grid` carries inline `style="…"` on sort headers, the
filter form, and pagination. The port converts each to a class hook in `app.css` built
from tokens.

**Rationale.** Principle VII forbids inline `style=""` except genuinely dynamic values;
none of these are dynamic. Porting them unchanged would import a constitution violation.

### D8 — Timeout and busy indicator

**Decision.** `babashka.process` with a 10s wait; on expiry `destroy-forcibly` the
process and return a structured timeout failure (FR-005a). The indicator is
`data-indicator:fetching` + `data-class:loading` + a CSS `transition-delay` of ~300ms
(M7), so a fast request never flashes and no glue item is spent.

**Failure shape.** `beads.client/run` returns `{:ok? false :kind :timeout|:exit|:parse
:exit-code n :stderr "…" :cmd [...]}` rather than throwing, so every caller renders an
error state instead of relying on an exception handler (FR-005, FR-005c).

### D9 — Two JS glue items, both pre-sanctioned

**Decision.** `resources/public/js/monocle.js` contains exactly two items, enumerated
in its header per Principle III.3:

1. **Keyboard/focus bookkeeping** (FR-037) — down/up + `j`/`k` move a roving selection,
   `Enter` clicks the selected row's link, `Escape` dismisses. Adapted from
   `office-grid.js` item 1, simplified from cell-level to row-level.
2. **`pushState` mirroring** (FR-033) — a `MutationObserver` on `data-query`, taken
   essentially verbatim from `office-grid.js` item 2, including its `replaceState`
   normalization of the initial entry so Back does not push spuriously.

`office-grid.js`'s third item (`beforeunload` dirty guard) is editing-only and dropped.

### D10 — `ui-conventions.md` gains a split-panel section first

**Decision.** Before implementing, add §9 to `docs/ui-conventions.md` describing the
master-detail pattern: two sibling morph targets, selection as a `data-class` mirror of
one signal, panel-only fetch on row activation, address carrying both list state and
open issue.

**Rationale.** Principle VIII and the document's own preamble: "If an interaction
doesn't classify, stop and extend this document first — that's a design decision, not
an implementation detail." Master-detail does not classify onto §3 as written.

## Open questions (do not block implementation)

- **O1 — comment JSON shape is unverified.** `bd comments <id> --json` returned `[]`
  for every issue sampled in `../thread`, so the populated shape is unknown. FR-029
  requires comments in the panel. *Handling*: implement against the observed empty-array
  contract, render nothing when empty, and treat the first populated response as the
  moment to confirm field names. A `^:integration` test should create and read a comment
  in a scratch workspace rather than guessing. Low risk — it affects one panel section.

  **RESOLVED 2026-08-13** (implementation session): a comment was created in a scratch
  workspace with `bd comments add` and read back with `--json` against bd 1.0.3. The
  populated shape is an array of objects with **`id`** (UUID), **`issue_id`**,
  **`author`**, **`text`**, and **`created_at`** (ISO instant). `beads/issue.clj`
  `parse-comments` implements exactly this; the `^:integration` test re-proves it.
- **O2 — `bd` version drift.** Monocle depends on `bd` 1.0.3's JSON keys and flag names.
  There is no version negotiation. *Handling*: Principle I.3 already confines parsing to
  `beads/issue.clj`; a startup log line recording `bd --version` makes drift diagnosable.
  Deferred — a compatibility check is not worth building before drift is observed. (To help mitigate, add a "bd version" flag onto the UI, in the info/nav bar)

### D11 — The tree forces the full fetch; everything is computed in-process

**Decision.** Fetch the workspace's full issue set on every list request
(`bd list --all -n 0`), assemble the tree, then filter, sort, and page in-process.
Paging counts roots, not rows.

**Why delegation cannot survive hierarchy** (M9):

- A delegated filter returns a flat, *filtered* set. Its members' parents are missing
  whenever a parent does not itself match — and FR-002f requires ancestors as context,
  so they must be present.
- The missing ancestors cannot be fetched cheaply: `--parent` is single-valued, so
  filling them in costs one invocation per parent (~2.8s for a 40-root page).
- `bd` cannot return a tree in JSON at all, so assembly is Monocle's job regardless.

**Cost — stated plainly.** Every list interaction now pays ~0.55s and 2.4 MB before
parsing, where the delegated path cost 0.07s. That is inside SC-002's 2s ceiling but it
is most of the budget, and it makes the busy indicator (D8) load-bearing on every
interaction instead of a rare courtesy. M10's payload trimming is the obvious lever if
this proves too slow.

**Rejected: keep the tree but delegate anyway**, backfilling absent ancestors with
per-parent queries. Correct, but slower than the thing it was avoiding.

**Rejected: drop hierarchy to keep delegation.** The flat list was the original design;
hierarchy was chosen deliberately as the more useful view for a tracker where 64% of
issues have a parent.

**Not reconsidered: caching.** A short-TTL cache would make the full fetch cheap across
a burst of interactions, and is more tempting now than at clarification time. It still
contradicts FR-004 and Principle I, and the measured cost still fits the budget, so it
stays rejected — but this is the decision to revisit **first** if the budget is ever
exceeded.

### D12 — Tree assembly must be defensive

**Decision.** Assembly treats as a root: any issue with no `parent`, any issue whose
`parent` id is absent from the fetched set, and any issue reachable from itself through
`parent`. A cycle is broken rather than followed.

**Rationale.** Zero orphans and zero cycles were observed (M9), but `bd` makes no
acyclicity guarantee to Monocle, and a `bd delete` of a parent could orphan a child
between two requests. The failure mode of trusting the data is an infinite loop inside
a request — a hang, not a wrong answer, and one the 10s timeout would surface as a
mysterious failure. A row that exists must be reachable: silently dropping an orphan
would violate FR-003's no-silent-exclusion rule.

### D13 — Sort applies to roots only (the simple model, chosen knowingly)

**Decision.** Sorting reorders the root set; children are ordered by the same key among
their siblings and never move out from under their parent. Paging slices roots.

**Rationale.** It is the model the author asked for, and it is the one with a coherent
answer to "where did this row go?" — a row's position is always its parent's position
plus its rank among siblings.

**Cost.** "Show me the 10 most recently closed issues" cannot be answered by sorting,
because a recently-closed depth-2 child sorts within its sibling group, not to the top
of the page. The answer is a *filter* plus a sort, not a sort alone.

**Alternative deferred, not rejected**: sort all issues flat and render hierarchy only
where the resulting order happens to keep families adjacent. More useful for
"most-recent-across-everything" questions, considerably harder to explain and to
implement, and not attempted in this pass.
