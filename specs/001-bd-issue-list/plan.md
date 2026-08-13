# Implementation Plan: Read-Only Beads Issue List

**Branch**: `001-bd-issue-list` | **Date**: 2026-08-13 | **Spec**: [spec.md](./spec.md)
**Input**: Feature specification from `/specs/001-bd-issue-list/spec.md`

## Summary

Monocle gains its first real surface: a server-rendered issue list for a selected Beads
workspace, a detail panel beside it, a workspace switcher in the top nav, and a
`bin/monocle` launcher. All issue data comes from `bd` invoked per request in the
workspace directory — no database, no cache.

The list is **hierarchical**: children render indented under their parents, and sorting
and paging apply to top-level issues only (FR-002d–f).

The technical shape follows from three measured facts (see [research.md](./research.md)):

1. **`bd` selects its workspace from the working directory.** Switching workspaces is
   `babashka.process` with a different `:dir` — not a connection, not a config reload.
2. **The tree forces a full fetch per request.** `bd list --json` is flat regardless of
   `--tree`, `--parent` accepts one id at a time, and ancestors must be present even
   when they do not match a filter. So Monocle fetches the workspace's full set
   (~0.55s, 2.4 MB), assembles the tree, then filters/sorts/pages in-process (FR-024a,
   research.md D11). **This supersedes the query-delegation decision** taken during
   clarification, which predated hierarchy.
3. **`thread`'s grid engine is reusable minus its editing half.** Its read-only
   rendering, sort headers, filter form, pagination, view-shell signals, and URL-sync
   glue port directly; everything Datomic-bound is dropped. Tree rendering is the one
   part it does not supply — `thread`'s grid is flat.

The novel work is tree assembly, the split-panel layout, the status-aware date column,
label pills, and the workspace layer. The grid mechanics are a port, not an invention.

## Technical Context

**Language/Version**: Clojure 1.12.4 on the JVM
**Primary Dependencies**: http-kit 2.8.1, reitit 0.10.1, hiccup 2.0.0-RC4, Integrant
1.0.1, Datastar Clojure SDK 1.0.0-RC11 + browser bundle v1.0.2 (pinned pair),
cheshire 6.2.0, babashka/process 0.6.25, telemere 1.2.1, clojure.java-time 1.4.3,
malli 0.20.1
**Storage**: None. `bd` is the source of truth for issue data (Principle I). Two
exceptions, neither issue data: `local/monocle.json` (workspace list, user-owned) and
`:ui/state-store` (in-process TTL KV, currently unused by this feature)
**Testing**: `clojure.test` via cognitect test-runner — `clojure -M:test` (excludes
`^:integration`), `clojure -M:test-integration` (tests that shell out to a real `bd`)
**Target Platform**: The developer's own machine, `http://localhost:7410`, no auth
**Project Type**: Single-process server-rendered web app; one composition root
**Performance Goals**: Every list interaction pays the full-set fetch the tree requires
— ~0.55s and 2.4 MB before parsing — and must stay inside the 2s SC-002 ceiling once
parsing, assembly, and rendering are added. `bd show --long` is 0.06s, so the detail
panel stays cheap. Payload trimming via `--format` templates is an untested lever
(research.md M10) if the budget gets tight
**Constraints**: No cache of issue data (FR-004 / Principle I); 10s timeout on every
`bd` invocation (FR-005a); **at most 2 JS glue items** (FR-039); no CSS literals
outside `tokens.css` (Principle VII); no inline `style=""` except dynamic values
**Scale/Scope**: ~900 issues per workspace measured; a handful of workspaces; one user.
5 user stories, 51 functional requirements, 9 success criteria

**No unresolved NEEDS CLARIFICATION** — the four open decisions were settled in the
clarification session and are recorded in the spec's Clarifications section.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-checked after Phase 1 design.*

Constitution v1.1.0. Both evaluations below are post-design.

| # | Gate | Pass? |
|---|------|-------|
| I | All durable data flows through `bd`; no database, no cache of issue data; parsing in one namespace; non-zero exits surface | **Yes** — `beads.client` is the only namespace that invokes `bd`; `beads.issue` is the only one that parses its JSON. Every request re-invokes. The full-set fetch is per-request, never retained. |
| II | New components in `system/load-config` with matching `init-key`; no hidden singletons; new settings in `config`; docstring per namespace | **Yes** — two new components (`:beads/client`, `:workspace/registry`), five new config values. Handlers receive them from the route-table closure; nothing reaches for a global. |
| III | Decision ladder tried in order; no client-side business logic; new glue enumerated and justified | **Yes** — sort/filter/page/panel are all rung (a) server round-trips; the busy indicator is rungs (c)+(d) (`data-indicator` + CSS delay); keyboard nav is the one *new* rung-(e) item, justified in FR-039. |
| IV | State placed by the ownership table; no client-only application state; no signal count that grows with data; server names signals | **Yes** — 10 fixed view-state signals regardless of row count. Which issue is open lives in the URL. Row selection marking is a `data-class` expression per row — an *attribute*, not a signal. |
| V | Stable ids; shared renderer; view state outside the morph target; no `data-signals` on fragments; GET+html reads; no `contentType: 'form'` | **Yes** — `#issue-grid` and `#issue-panel` are the two morph targets, both rendered by the same functions the full page uses; signals live on the shell outside both. All reads are GET+html. |
| VI | Everything interpolated into a Datastar expression is URL-encoded, a literal, or a signal ref; seeds via cheshire | **Yes** — ported `query-string` URL-encodes every param; issue ids entering the row-selection expression go through `cheshire/generate-string`, never raw interpolation. |
| VII | No new literal in `app.css`; component rules scoped to a class hook; no inline `style=""` | **Yes** — new tokens for pill, panel, and indicator; the ported grid's inline `style=""` attributes are converted to classes during the port (see research.md D7). |
| VIII | Dated `docs/decisions.md` entry for choices that foreclose alternatives; `ui-conventions.md` extended before inventing an interaction | **Yes** — two entries written: the original three decisions (query delegation, split-panel morph strategy, grid port) and the hierarchy entry that supersedes the first of them. `ui-conventions.md` §9 (master-detail) was added *before* design proceeded, since it is a pattern §3 does not classify. |

**Initial evaluation**: PASS, with one item flagged for design — the split panel is an
interaction `docs/ui-conventions.md` does not currently describe, and Principle VIII
requires extending that document *first*. Carried into Phase 1 as a deliverable.

**Post-design evaluation**: PASS. No gate required a justification, so Complexity
Tracking below is empty.

## Project Structure

### Documentation (this feature)

```text
specs/001-bd-issue-list/
├── spec.md              # Feature specification (clarified)
├── plan.md              # This file
├── research.md          # Phase 0: measured facts + design decisions D1–D10
├── data-model.md        # Phase 1: entities, field mapping, validation
├── contracts/
│   ├── http-routes.md   # Phase 1: route table, morph targets, query params
│   └── bd-cli.md        # Phase 1: the `bd` invocations Monocle depends on
├── quickstart.md        # Phase 1: run it, verify each user story
└── checklists/
    └── requirements.md  # Spec quality checklist (from /speckit-specify)
```

### Source Code (repository root)

New files marked **NEW**; everything else exists and is edited.

```text
bin/
└── monocle                     NEW  launcher: prereq checks, server, open browser

src/mlimotte/monocle/
├── system.clj                       + :beads/client, :workspace/registry components
├── config.clj                       + BD_BIN, BD_TIMEOUT_MS, WORKSPACES_FILE,
│                                      PAGE_SIZE, DEFAULT_WORKSPACE
├── server.clj                       + route table (see contracts/http-routes.md)
├── beads/                      NEW  the `bd` boundary — Principle I.3 lives here
│   ├── client.clj              NEW  invoke bd in a directory; timeout; exit/stderr
│   ├── issue.clj               NEW  parse bd JSON → issue maps; the ONLY parser
│   ├── tree.clj                NEW  flat seq → tree; cycle/orphan guard (D11, D12)
│   └── query.clj               NEW  filter/sort/page over the tree; bd-matching semantics
├── workspace.clj               NEW  registry: read/write config, canonicalize, validate
└── web/
    ├── views.clj                    + page shell w/ top nav, list page, standalone page
    ├── grid.clj                NEW  ported read-only grid engine (from thread)
    ├── issue_panel.clj         NEW  detail panel renderer + not-found state
    ├── nav.clj                 NEW  top nav + workspace selector + add-workspace form
    ├── datastar.clj                 (unchanged — html-fragment already takes N elements)
    ├── assets.clj                   (unchanged)
    └── kvstore.clj                  (unchanged — not used by this feature)

resources/public/
├── css/tokens.css                   + pill, panel, grid, indicator tokens
├── css/app.css                      + .monocle-grid, .issue-panel, .label-pill, …
└── js/monocle.js               NEW  the TWO glue items (FR-039), enumerated in header

test/mlimotte/monocle/
├── beads/issue_test.clj        NEW  parsing: sparse fields, dates, labels (unit)
├── beads/tree_test.clj         NEW  assembly, orphans, cycles, filter-keeps-lineage
├── beads/query_test.clj        NEW  filter/sort/page over a tree; bd-matching semantics
├── workspace_test.clj          NEW  canonicalization, duplicates, validation (unit)
├── web/grid_test.clj           NEW  date column, pills, query-string encoding (unit)
└── beads/client_test.clj       NEW  ^:integration — real `bd`, timeout, failure

docs/
├── ui-conventions.md                + §9 master-detail split panel (Principle VIII)
└── decisions.md                     + 3 entries (append-only)
```

**Structure Decision**: The feature adds one new top-level namespace group,
`mlimotte.monocle.beads.*`, which is the `bd` boundary Principle I.3 demands — a change
in `bd`'s output shape breaks in `beads/issue.clj` and nowhere else. `workspace.clj`
sits at the top level rather than under `beads/` because a workspace is Monocle's own
concept (a user-registered directory), not something `bd` reports. Web rendering splits
by surface (`grid`, `issue_panel`, `nav`) so the grid stays generic enough to be reused
by later features, matching how `thread.office.grid` earned its reuse.

## Complexity Tracking

No constitution gate required a violation or justification. Table intentionally empty.

| Violation | Why Needed | Simpler Alternative Rejected Because |
|-----------|------------|-------------------------------------|
| *(none)* | | |
