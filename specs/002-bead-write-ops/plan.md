# Implementation Plan: Bead Write Operations

**Branch**: `002-bead-write-ops` | **Date**: 2026-08-15 | **Spec**: [spec.md](./spec.md)
**Input**: Feature specification from `/specs/002-bead-write-ops/spec.md`

## Summary

Turn the 001 viewer into an editor: click-to-edit fields on the list row and the detail
panel, a close action that asks why, label add/remove, and a create form in the nav.

The technical shape is `thread`'s click-to-edit grid pattern, ported the rest of the
way. 001 deliberately took only the read half of `thread/office/grid.clj` and dropped
"the editing half (`editor-cell`, the signal naming scheme, the transaction pipeline)"
(decisions.md 2026-08-13). This feature re-adds it, with three changes forced by the
spec and by Beads:

1. **Commits are per-editor, not batched.** No page-level Save button, no transaction
   pipeline — each editor commits itself (FR-005), so the handler is told which field
   it is writing and never parses a signal name (research D2).
2. **Signal names hex-encode the issue id.** Beads ids contain `-` and `.`, and
   `$monocle-4jc` is subtraction, not a signal reference (research D1).
3. **Writes are SSE.** Every commit patches an element *and* clears that editor's
   signals in one response, which is exactly the case ui-conventions §4 reserves SSE
   for. `web/datastar.clj` gains its first SSE helper.

Conflict detection (FR-002a) needs no new mechanism: `thread`'s `orig_*` baseline is
already described in its own source as a CAS baseline. The re-read it compares against
is required anyway by FR-003.

## Technical Context

**Language/Version**: Clojure 1.12.4 on the JVM
**Primary Dependencies**: http-kit 2.8.1, reitit 0.10.1, hiccup 2.0.0-RC4, Datastar SDK
1.0.0-RC11 (+ its http-kit SSE adapter, already in `deps.edn` and until now unused),
integrant 1.0.1, babashka.process 0.6.25, cheshire 6.2.0, telemere 1.2.1
**Storage**: None. Beads via the `bd` CLI is the only durable store (Principle I).
Transient UI state in `:ui/state-store` (`web/kvstore`, TTL'd atom).
**Testing**: `clojure -M:test` (cognitect runner, excludes `^:integration`);
`clojure -M:test-integration` for tests needing a real `bd`
**Target Platform**: localhost only — http-kit bound to the loopback address, no auth
(FR-046)
**Project Type**: Server-rendered hypermedia web app; one process, one composition root
**Performance Goals**: a committed change visible in the tracker and the UI within 2 s
on a 1000-issue workspace (SC-002); a title corrected in ≤3 interactions and under 10 s
(SC-001)
**Constraints**: no cache of issue data (Principle I.2); every write is a `bd`
invocation; long-form fields cap at 64 KiB (research M2); one JS glue file, every item
enumerated (Principle III.3)
**Scale/Scope**: one user, one machine. 5 user stories, 61 functional requirements,
11 success criteria. Editors bounded by human effort — a few dozen concurrent unsaved
edits at ≈200 bytes of query string each (research D1).

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| # | Gate | Pass? |
|---|------|-------|
| I | All durable data flows through `bd`; no database, no on-disk/in-memory cache of issue data. `bd` parsing lives in one namespace per concern; non-zero exits surface as visible errors. | **Yes** — every write is a `bd` invocation; argv construction and result classification stay in `beads/client.clj` (decisions.md 2026-08-15). The one cache is the status/type vocabulary, which FR-014a establishes as tracker *configuration*, exempt by I.2's own wording. Suggestion lists are issue-derived and explicitly not cached (FR-016b). |
| II | New components declared in `system/load-config` with matching `init-key`; no hidden singletons; every new path/port/env value in `config`; every new namespace has a docstring. | **Yes** — no new components (research D6 reuses `:ui/state-store` rather than adding one). The 64 KiB field cap becomes a named value in `config`. Both new namespaces carry docstrings; `kvstore`'s is widened in the same change, per II.4. |
| III | Each interaction tried against the ladder in order, stopping at the first rung that works. No business logic or data derivation on the client. Any new JS glue item enumerated and justified in the glue file header. | **Yes** — editors are server-rendered fragments (rung a); cancel is a signal reset (rung d); one new glue item, the `beforeunload` dirty guard, which §6 names as legitimate and which browsers genuinely require a real listener for. In-page navigation guards stay declarative. |
| IV | Every piece of state placed by the ownership table. No client-only application state; no signal count that grows with the data; signal names generated server-side only. | **Yes** — pending/baseline/dirty signals are exactly the bounded exception IV.2 was amended to license (constitution 1.1.0), and the bound is stated: ≈200 bytes per open editor, seeded only for editors the user opened (FR-048). `dcount` is one fixed signal. Names are generated server-side and never reconstructed in glue. |
| V | Fragments carry stable ids and reuse the page's renderer; view state outside the morph target; no `data-signals` for pending/baseline on a fragment; reads GET+html, element+signal writes SSE; no `contentType: 'form'`. | **Yes, with a reading recorded below** — ids stable, renderers shared, reads GET+html, writes SSE, no form content type. |
| VI | Everything interpolated into a Datastar expression is URL-encoded, a server-computed literal, or a signal reference. Signal seeds go through cheshire. | **Yes** — ids reach expressions only URL-encoded inside `@get`/`@post` URLs; seeds go through `cheshire/generate-string`; the unsaved-edit guard interpolates only `$dcount` and a literal string. User text never enters an expression. |
| VII | No new literal in `app.css` (token first); component rules scoped to a class hook; no inline `style=""` except genuinely dynamic values. | **Yes** — editor controls, the notice region, and the conflict block each add tokens first, then rules scoped to `.cell-editor`, `.notice`, `.conflict`. |
| VIII | Choices that foreclose an alternative get a dated `docs/decisions.md` entry; interactions that don't classify onto `docs/ui-conventions.md` extend that doc first. | **Yes, as scheduled work** — click-to-edit does **not** classify onto §§1–9, so ui-conventions gains a section **before** the editors are built, not after. Three decisions.md entries are owed: the third glue item, the SSE write path, and the V.5 reading below. |

### The one reading worth recording (gate V)

Principle V.5 says a fragment "MUST NOT emit `data-signals` for pending/baseline
signals". The editor fragment emits **`data-signals__ifmissing`** for exactly those
signals — which is how `thread` does it, and how a re-opened editor keeps an
in-progress edit.

The stated rationale for V.5 is that re-emitting "resets the user's edits". The
`__ifmissing` modifier writes only when the signal is absent, so it cannot reset
anything: the intent is satisfied, while the literal wording is ambiguous about whether
the modified attribute counts. **This is treated as compliant**, and the reading is
written into `docs/ui-conventions.md` and `docs/decisions.md` rather than left for the
next reader to re-derive. Plain `data-signals` for these signals remains prohibited.

If a reviewer rejects that reading, the fallback is to seed both signals from the
editor's own control values instead of an attribute — more expression, no behaviour
change — and this becomes a Complexity Tracking row instead.

## Project Structure

### Documentation (this feature)

```text
specs/002-bead-write-ops/
├── plan.md              # This file
├── spec.md              # 61 FRs, 11 SCs, 6 clarifications
├── research.md          # Phase 0 — 6 measured facts, 10 decisions
├── data-model.md        # Phase 1
├── quickstart.md        # Phase 1
├── contracts/
│   ├── bd-cli.md        # the write half of the bd contract
│   └── http-routes.md   # new routes + morph targets
├── checklists/
│   └── requirements.md
└── tasks.md             # /speckit.tasks — NOT created here
```

### Source Code (repository root)

`+` new, `~` modified, unmarked untouched.

```text
src/mlimotte/monocle/
├── system.clj          ~ kvstore docstring reference only; no new component
├── config.clj          ~ + max field length (64 KiB, research M2)
├── server.clj          ~ + 4 routes (field editor GET, field commit, close,
│                         create, label) — route SHAPE change, needs (reset)
├── beads/
│   ├── client.clj      ~ + update-issue! close-issue! create-issue!
│   │                     add-label! remove-label! statuses types
│   ├── issue.clj       ~ parse the write responses' short record (research M3)
│   ├── query.clj         untouched
│   └── tree.clj          untouched
└── web/
    ├── views.clj       ~ #notice in the shell; wire editors into the grid
    ├── editors.clj     + signal naming, editor controls, read<->edit swap,
    │                     conflict block. Rendering only, knows no bd.
    ├── writes.clj      + write handlers; owns SSE + the re-read/re-render loop
    ├── issue_panel.clj ~ fields render through editors/field
    ├── grid.clj        ~ title cell hosts the pencil + editor swap
    ├── nav.clj         ~ + create control, left of the workspace selector
    ├── datastar.clj    ~ + first SSE helper, beside html-fragment
    ├── kvstore.clj     ~ docstring widened: also holds tracker vocabulary (D6)
    └── assets.clj        untouched

resources/public/
├── css/tokens.css      ~ + editor, notice, conflict tokens
├── css/app.css         ~ + .cell-editor .notice .conflict rule groups
└── js/monocle.js       ~ + item 3: beforeunload dirty guard (owes a decision)

test/mlimotte/monocle/  ~ mirrors src/; write paths tested against a throwaway
                          `bd init` workspace under ^:integration
docs/
├── ui-conventions.md   ~ NEW SECTION on click-to-edit — written FIRST (VIII.3)
└── decisions.md        ~ 3 appended entries (glue item 3, SSE writes, V.5 reading)
```

**Structure Decision**: no new top-level directory — Monocle is one process with one
composition root. The feature adds two namespaces under `web/` (`editors` for
rendering, `writes` for transport) and extends `beads/client` for the write verbs. The
split exists so editor rendering is testable without a running `bd`, and so the write
pipeline does not land inside `views.clj` or inside `issue_panel.clj`, whose docstring
promises it does "rendering only… no data access".

## Phase ordering

Story priorities from the spec drive the order; each is independently shippable.

| Phase | Delivers | Gate to the next |
|---|---|---|
| 0 | ui-conventions section; tokens; `datastar` SSE helper; `client` write verbs; `#notice` | The doc exists before the pattern it governs (VIII.3) |
| 1 | **US1** — title editing, list + panel, with conflict detection | The whole write path proven on one field |
| 2 | **US2** — every other field; the three editor kinds | Editor kinds generalised from US1's one |
| 3 | **US3** — close with reason; status editor omits `closed` | Depends on US2's status editor |
| 4 | **US4** — create from the nav | Independent; could swap with 3 |
| 5 | **US5** — label add/remove | Narrowest slice, ships last |

Phase 0 is not optional scaffolding: Principle VIII.3 requires the conventions doc to
be extended *before* an interaction that does not classify onto it is implemented, and
click-to-edit does not classify onto §§1–9.

## Complexity Tracking

> No Constitution Check violations. The single judgment call — reading
> `data-signals__ifmissing` as compliant with Principle V.5 — is recorded above with
> its fallback, and is a documentation obligation rather than an unjustified deviation.
