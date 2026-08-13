# Handoff — 001 Read-Only Beads Issue List

Written 2026-08-13 at the end of the planning session. **No feature code has been
written yet.** Everything below is planning output plus a green scaffold.

## Where things stand

| | |
|---|---|
| Repo state | All work committed on the jj working copy. **No remote — nothing to push, and you must not.** |
| Test suite | `clojure -M:test` → 2 tests, 8 assertions, **0 failures** |
| Beads | 46 issues under epic **`monocle-4mk`** (7 epics, 39 tasks), all `open`, no dependency cycles |
| Code written | None. `src/` is the scaffold from the first commit |

## Start here

```bash
bd ready          # → monocle-4mk.1 and monocle-4mk.2, the only unblocked leaf tasks
bd show monocle-4mk.1
```

Both are setup, independent of each other, and unblock everything else:

- **`monocle-4mk.1`** — six config values in `config.clj` (including `SERVER_IP`)
- **`monocle-4mk.2`** — design tokens in `tokens.css`

Then the critical path runs eight deep:

```
.1 config → .3.1 client → .3.2 issue → .3.3 tree → .3.4 query
         → .4.1 grid port → .4.2 tree render → .4.5 list page
```

Everything else hangs off that. `bd dep tree monocle-4mk.4.5` shows it. Once `.4.5`
lands, US2 / US3 / US4 open up in parallel; `workspace.clj` (`.3.5`) runs in parallel
with the whole client→query chain, since it only needs config.

Use `/speckit-beadsimpl` to drive implementation — not ad-hoc edits.

## Reading order

1. **`.specify/memory/constitution.md`** (v1.1.0) — eight principles, non-negotiable.
   The plan's Constitution Check maps each to how this feature satisfies it.
2. **`spec.md`** — 54 FRs. Read the **Clarifications** section first; one of its four
   answers is marked superseded, and knowing which saves confusion.
3. **`plan.md`** — the source layout you're building into, and the gate table.
4. **`research.md`** — *the why*. Ten measured facts (M1–M10) and thirteen decisions
   (D1–D13). Read this before questioning any design choice; most of them have a
   measurement behind them.
5. **`contracts/bd-cli.md`** and **`contracts/http-routes.md`** — the exact `bd`
   invocations and route shapes to build against.
6. **`quickstart.md`** — the verification checklist; it's what `monocle-4mk.10.4`
   walks at the end.
7. **`docs/ui-conventions.md`** — required before touching anything under
   `web/` or `resources/public/`. §9 (master-detail) was written for this feature.

Individual issues carry their own design rationale and acceptance criteria; the
measurements are embedded in them, so you shouldn't need to re-derive anything.

## Six things that will bite you

1. **Route *shape* changes need `(reset)`, not a namespace reload.** The route table
   compiles at server start; handler bodies hot-reload through var refs. A new route
   that 404s is almost always a missed `(reset)`.
2. **Never `clojure -M:test -i :integration`.** Extra args append to the alias's
   `:main-opts`, and the cognitect runner ANDs inclusion with exclusion — you get
   **zero tests selected** and a green "pass". Use `clojure -M:test-integration`.
3. **Datastar v1.0 colon syntax fails silently.** `data-on:click`, not
   `data-on-click`. No console error; the attribute is simply ignored.
4. **`bd` omits empty fields entirely.** Every issue's JSON carries a different subset
   of the 24 keys. Never assume a key is present. This is the single most likely source
   of NPEs in `beads/issue.clj`.
5. **`bd list --json` gives `dependencies[]` an *empty* `dependency_type`.** Only
   `bd show --json` populates it. And `bd list --parent <epic>` returns direct children
   only, not the subtree. Build any dependency graph from `bd show`.
6. **The full fetch on every list request is deliberate.** ~0.55s and 2.4 MB per
   interaction is not an oversight to optimize away — it's forced by hierarchy
   (research.md **D11**, which supersedes D1). If you're tempted to cache, read D11
   first; caching is barred by Principle I and the budget still fits.

## Known unknowns — deliberately left open

- **`bd comments --json` shape is unverified** (research.md **O1**). It returned `[]`
  for every issue sampled. `monocle-4mk.6.7` implements against the empty-array
  contract and its acceptance criteria **forbid guessing field names into production
  code**; `monocle-4mk.10.3` creates a real comment and writes the confirmed shape back
  into `research.md` and `contracts/bd-cli.md`.
- **`bd list --format` Go templates produced no rows** (research.md **M10**). Three
  attempts, several field-name spellings. If the 2s budget gets tight, this is the
  first lever — a template emitting only the ~8 fields the list needs could cut the
  payload by an order of magnitude. Investigate before considering a cache.
- **`FR-027` (localhost-only bind) is specced but not yet coded.** `server.clj:73`
  currently passes only `{:port port}`, and http-kit's default is `:ip 0.0.0.0` — so
  the app as it stands would serve on every interface with no auth. **`monocle-4mk.3.7`
  fixes it and blocks `monocle-4mk.4.7` (the launcher)**, so the exposing command
  cannot ship first. Don't reorder that.

## Hard rules

- **Never `jj git push`, `git push`, `git remote add`, or `bd dolt push`.** There is no
  remote. Never move `main`. Unpushed work is the expected end state, not an incomplete
  session. Detached HEAD is normal under jj — read state with `jj st` / `jj log`.
- **No cache of issue data, no database.** Principle I. `:ui/state-store` and
  `local/monocle.json` are the only things that outlive a request.
- **At most two JS glue items** (`monocle-4mk.6.4` pushState, `monocle-4mk.6.5`
  keyboard), both enumerated in the glue file header. A third is a design decision
  requiring a `docs/decisions.md` entry, not an implementation detail.
- **No literals in `app.css`** — add a token to `tokens.css` first. No inline
  `style=""` except genuinely dynamic values.
- **Append to `docs/decisions.md`** (dated, with the cost) when a choice forecloses an
  alternative. Never edit or delete an existing entry.
- **`bd` for all task tracking.** No TodoWrite, no markdown TODO lists.

## What changed late in planning

Two reversals landed after the initial plan; both are recorded in `docs/decisions.md`
and `research.md`, but they're worth knowing up front because the superseded reasoning
is still visible in places:

1. **Hierarchy reversed query delegation.** The list is a tree, which forces the full
   fetch (D1 → D11). The Q1 clarification in `spec.md` is struck through and marked
   superseded; don't implement it.
2. **Constitution went to 1.1.0** — Principle IV.2 gained a bounded exception letting
   the signal set scale with *unsaved edits*. Not used by this read-only feature, but
   it's what will license the click-to-edit pattern when CRUD arrives.
