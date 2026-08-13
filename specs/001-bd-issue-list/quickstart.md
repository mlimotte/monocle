# Quickstart — 001 Read-Only Beads Issue List

How to run the feature and verify each user story by hand. Written to be usable before
the code exists: the commands are the contract.

## Prerequisites

```bash
bd --version          # 1.0.3 verified; the JSON contract is pinned to it
clojure --version     # deps.edn targets Clojure 1.12.4
```

At least two Beads workspaces make US2 meaningful. On this machine:
`~/projects/monocle` (1 issue) and `~/projects/thread` (869 issues, 20 open) — the
second is the one that exercises scale.

## Run it

Either the launcher:

```bash
bin/monocle            # starts the server, opens the default browser
```

or the REPL, which is what you want while developing:

```bash
clj -M:dev
```
```clojure
(go)       ; → http://localhost:7410
(reset)    ; after editing — REQUIRED when a route's shape changed
(halt)
```

`(reset)` vs namespace reload matters here: handler *bodies* hot-reload through var
refs (`#'views/list-page`), but the route table compiles at server start. A new route
that 404s is almost always a missing `(reset)`.

## Verify each story

### US1 — the list (P1)

```bash
cd ~/projects/thread && bin/monocle
```

- [ ] Rows appear with id, status, type, priority, title, assignee, label pills, date
- [ ] Label pills render as discrete badges, not a comma-joined string (FR-002a)
- [ ] Date cells name their event — "closed 3d ago", "started 2d ago", "created 5w ago"
- [ ] **Children are indented under their parents**, three depths distinguishable

Check the tree against the data:

```bash
bd list --all --json -n 0 > /tmp/all.json
jq -r 'INDEX(.id) as $ix | [.[] | . as $i | [range(0;10)]
  | reduce .[] as $_ ({n:$i,d:0};
      if .n.parent and $ix[.n.parent] then {n:$ix[.n.parent], d:(.d+1)} else . end)
  | .d] | group_by(.) | map({depth:.[0], n:length}) | .[] | "depth \(.depth)\t\(.n)"' /tmp/all.json
# → 312 roots / 277 at depth 1 / 283 at depth 2 in thread
```

- [ ] Root count on screen (across all pages) matches
      `bd list --all --no-parent --json -n 0 | jq length`
- [ ] `thread-biuh` shows its 6 children indented beneath it
      (`bd list --all --parent thread-biuh --json -n 0 | jq length` → 6)

Check the date fallback across all three branches:

```bash
bd list --all --json -n 0 | jq -r '
  [ (map(select(.closed_at))     | length),
    (map(select(.started_at and (.closed_at|not)) | length)),
    (map(select((.closed_at|not) and (.started_at|not))) | length) ] | @tsv'
# → closed / started-only / created-only  (expect ~850 / 2 / 17 in thread)
```

The started branch fires for **2 issues** — find them and confirm they say "started":

```bash
bd list --all --json -n 0 | jq -r '.[] | select(.started_at and (.closed_at|not)) | .id'
```

Failure paths:

- [ ] `PATH= bin/monocle` → names the missing `bd`, exits non-zero (FR-020)
- [ ] Stop the Dolt server, reload → error state with stderr, **not** an empty table
- [ ] Create an issue in another terminal, reload → it appears (SC-007, no cache)

### US2 — workspace switching (P2)

- [ ] Selector lists every configured workspace, active one marked
- [ ] Switching re-renders the list; no restart
- [ ] Selection survives a page reload
- [ ] `mv ~/projects/thread ~/projects/thread-moved` then select it → specific error
      naming the path; other workspaces still selectable (then move it back)

### US3 — the detail panel (P3)

- [ ] Clicking a row opens it **beside** the list; the list stays visible
- [ ] Clicking another row swaps only the panel — list does not scroll or reload
- [ ] `thread-gmdn` (a description of tens of KB) stays navigable
- [ ] `thread-biuh.5` shows relatives as **id + title + relationship** only — not their
      full records (FR-031; `bd show thread-biuh.5 --long --json` inlines several KB
      of dependent descriptions, and none of it should appear)
- [ ] Long-form text keeps its line structure in monospace; no Markdown reflow
- [ ] "Open full page" opens `/issue/<id>` in a new tab, standalone
- [ ] Middle-click a row → opens the same address in a tab (FR-038)
- [ ] Reload with a panel open → same list state *and* same issue (FR-033)
- [ ] Escape dismisses; the address stops naming the issue (FR-034)
- [ ] `↓`/`↑`/`j`/`k` move the selection, `Enter` opens it (FR-037)
- [ ] `/issue/nonexistent-1` → not-found naming the id and workspace (FR-035)

### US4 — sort and filter (P4)

Each control should agree with its `bd` equivalent:

```bash
bd list --status open --type task --json | jq length
bd list --label US1 --json | jq length          # AND semantics
bd list --title-contains panel --json | jq length   # case-insensitive
```

- [ ] Every sort and filter lands inside the 2s ceiling — all of them pay the full
      fetch now (~0.55s + parse + tree assembly), so watch the slowest, not the fastest
- [ ] Sorting reorders **top-level** issues; no child moves out from under its parent
- [ ] A filter matching only a depth-2 child still shows its parent and grandparent,
      visibly marked as context, and the count reads 1 (FR-002f)
- [ ] Active filters are visible and clear in one action
- [ ] A filter matching nothing explains that filters are hiding everything
- [ ] Page boundaries fall between top-level issues — no subtree split across pages;
      row counts per page vary, which is expected (FR-002e)

### US5 — register a workspace (P5)

All four of these must resolve to **one** entry (FR-017):

```
~/projects/thread
./thread                       (submitted from ~/projects)
/Users/<you>/projects/thread/  (trailing slash)
a symlink pointing at it:  ln -s ~/projects/thread /tmp/thread-link
```

- [ ] Each is recognized as the existing entry, not added again
- [ ] `/tmp` (no `.beads/`) → rejected, naming that check; file unchanged
- [ ] `/does/not/exist` → rejected, naming that check
- [ ] Registration persists across a restart
- [ ] `local/monocle.json` still parses and preserves order

## Tests

```bash
clojure -M:test                 # unit — parsing, query building, canonicalization
clojure -M:test-integration     # shells out to a real `bd`
```

Never `clojure -M:test -i :integration` — extra args append to the alias's `:main-opts`
and the runner ANDs inclusion with exclusion, silently selecting zero tests.

## Performance baselines

Measured on `../thread` (869 issues), 2026-08-13 — regressions against these are worth
investigating:

| Path | Expected |
|---|---|
| Full set `bd list --all -n 0` — **every list request** | ~0.55s, 2.4 MB |
| `bd show <id> --long` — every panel open | ~0.06s |
| List interaction end to end (fetch + parse + tree + render) | must stay < 2s (SC-002) |
| Cold start → visible list | < 10s (SC-001) |

The full fetch is unavoidable while the list is a tree (research.md D11). If the 2s
budget gets tight, the first lever is trimming the payload (M10), and only then
revisiting the no-cache rule.
