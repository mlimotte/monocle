# Phase 1 — Data Model

Three entities. Only one is persisted by Monocle, and it holds no issue data.

## Issue

Read from `bd`, never stored. Not a record type — a plain map with namespaced-free
keyword keys, converted once in `beads/issue.clj` (the only parser, per Principle I.3).

**`bd` omits empty fields entirely**, so every parsed issue carries a different subset.
Nothing downstream may assume a key is present.

| Key | From | Type | Notes |
|---|---|---|---|
| `:id` | `id` | string | e.g. `thread-biuh.5`; unique **within a workspace only** |
| `:title` | `title` | string | |
| `:status` | `status` | string | `open`, `in_progress`, `blocked`, `deferred`, `closed` |
| `:type` | `issue_type` | string | `bug`, `feature`, `task`, `epic`, `chore`, `decision`, … |
| `:priority` | `priority` | long | 0–4, **0 = highest** |
| `:assignee` | `assignee` | string? | absent when unassigned |
| `:owner` | `owner` | string? | e.g. an email |
| `:labels` | `labels` | vector of string | absent when none — **not** `[]` |
| `:parent` | `parent` | string? | issue id |
| `:created-at` | `created_at` | Instant | always present |
| `:updated-at` | `updated_at` | Instant | always present |
| `:started-at` | `started_at` | Instant? | 440/869; only 2 still open |
| `:closed-at` | `closed_at` | Instant? | present iff status = closed (850/850) |
| `:close-reason` | `close_reason` | string? | closed issues |
| `:description` | `description` | string? | long-form; newlines significant |
| `:design` | `design` | string? | long-form |
| `:acceptance` | `acceptance_criteria` | string? | long-form |
| `:notes` | `notes` | string? | long-form |
| `:estimated-minutes` | `estimated_minutes` | long? | |
| `:created-by` | `created_by` | string? | **an author, not a date** |
| `:comment-count` | `comment_count` | long? | `bd list` only |
| `:dependency-count` | `dependency_count` | long? | `bd list` only |
| `:dependent-count` | `dependent_count` | long? | `bd list` only |
| `:dependencies` | `dependencies` | vector of Relation | see below |
| `:dependents` | `dependents` | vector of Relation | **`bd show --long` only** |

### Derived: tree position (FR-002d–f)

`bd list --json` returns a **flat array** — `--tree` changes only the human-readable
output, never the JSON, and there is no `children` key. Monocle assembles the tree from
`:parent`.

| Derived key | Meaning |
|---|---|
| `:children` | ordered vector of child issues, sorted by the active sort key |
| `:depth` | 0-based nesting level; `../thread` reaches depth 2 |
| `:match?` | true if the issue satisfies the active filter; false = context row (FR-002f) |

**Terminology**: a **root** is a **top-level issue** — the two names are used
interchangeably here and in the spec. "Root" is used for the assembly algorithm below;
"top-level issue" is used in the requirements, because it is what the user sees.

Assembly rules:

- **Root set** = issues with no `:parent`, *plus* any issue whose `:parent` names an id
  absent from the fetched set (an orphan renders at top level rather than vanishing).
- **Cycle guard** — an issue reachable from itself through `:parent` MUST be treated as
  a root and the cycle broken. Assembly must terminate on adversarial data; `bd` does
  not guarantee acyclicity to Monocle.
- **Filtering keeps lineage**: if any descendant matches, its ancestors are retained
  with `:match? false`. A subtree with no match anywhere is dropped entirely.
- **Sorting and paging apply to the root set only.** Children are sorted among their
  siblings by the same key. A page is *N roots plus every descendant of those roots*.

Measured in `../thread` (872 issues): 312 roots, 277 at depth 1, 283 at depth 2;
115 distinct parents; largest sibling group 16; **zero orphans** in a full fetch.

### Derived: the status-aware date (FR-002b)

Not a stored field. A pure function over a parsed issue:

```
date-cell(issue) →
  closed-at  present → {:event :closed  :at closed-at}
  started-at present → {:event :started :at started-at}
  otherwise          → {:event :created :at created-at}
```

FR-002c makes this a **fallback chain**, not a lookup: a closed issue missing
`closed_at` falls through to `started` then `created`, and the rendered cell always
names the event it settled on. `:created-at` is the guaranteed floor (869/869).

### Relation (nested inside `:dependencies` / `:dependents`)

`bd show --long --json` inlines each relative's **entire record** — description, notes,
close reason and all. Only four fields are read; the rest are discarded at parse time
so they never reach a renderer (FR-031).

| Key | From | Notes |
|---|---|---|
| `:id` | `id` | |
| `:title` | `title` | |
| `:status` | `status` | for styling a closed relative |
| `:relation` | `dependency_type` | `parent-child`, `blocks` |

**Validation**: a relation whose `:id` is not in the active workspace renders as plain
text with no link (edge case), since ids are workspace-scoped.

## Workspace

Monocle's own concept — a directory the user registered. Persisted in
`local/monocle.json`.

| Key | Type | Rules |
|---|---|---|
| `:path` | string | **Canonical**: `~` expanded, absolute, symlinks resolved, no trailing separator (FR-015a). This is the identity. |
| `:label` | string | Display name; defaults to the canonical path's final segment (FR-014). Never derived at read time — stored, so renaming a directory does not silently rename the entry. |

Derived at read time, never stored:

| Key | Meaning |
|---|---|
| `:reachable?` | directory exists **and** contains `.beads/` |
| `:active?` | equals the currently selected workspace |

### Validation (FR-016) — ordered, first failure wins

| # | Check | Message names |
|---|---|---|
| 1 | Non-blank after `~` expansion | the empty input |
| 2 | Path exists | the expanded path |
| 3 | Is a directory | the path, and that it is a file |
| 4 | Canonicalizes (`toRealPath`) | the path and the I/O failure |
| 5 | Contains `.beads/` | the path, and that it is not a Beads workspace |
| 6 | Canonical path not already registered | the **existing entry's label** — and selects it instead of erroring (FR-017) |

Checks 2 and 4 overlap (`toRealPath` throws on a missing path); check 2 runs first so
the common failure gets the clearer message rather than an `IOException`.

### Identity examples (FR-017)

All of these resolve to the single entry `/Users/me/projects/thread`:

```
~/projects/thread          ./thread  (from ~/projects)
/Users/me/projects/thread/   a symlink pointing at it
```

## Workspace configuration file

`local/monocle.json` — the **only** thing Monocle writes. Contains no issue data.
`local/` is already git-ignored.

```json
{
  "version": 1,
  "workspaces": [
    { "path": "/Users/me/projects/monocle", "label": "monocle" },
    { "path": "/Users/me/projects/thread",  "label": "thread" }
  ]
}
```

- **Order is meaningful** — it is the selector's order, and it is preserved on write.
- **Missing file** → start with the launch directory as the sole workspace; do not
  create the file until the first registration (edge case).
- **Malformed file** → start, report that it could not be read, and **do not
  overwrite** (edge case). The user's file is never destroyed by a parse failure.
- `version` exists so a future shape change is detectable rather than silently
  mis-parsed.

## View state

Not persisted anywhere; listed here because Principle IV requires every piece of state
to have a named home. **Ten signals, fixed regardless of row count.**

| Signal | Holds | Maps to |
|---|---|---|
| `$gq` | title text match | `--title-contains` |
| `$gstatus` | status filter | `--status` / `--all` |
| `$gtype` | issue type | `--type` |
| `$gpriority` | priority | `--priority` |
| `$gassignee` | assignee | `--assignee` |
| `$glabel` | label | `--label` |
| `$gsort` | sort key | `--sort` (or the in-process date sort) |
| `$gdir` | direction | `-r` |
| `$gpage` | page number | `--limit` arithmetic (FR-024b) |
| `$gissue` | open issue id | drives `#issue-panel` + row selection marking |

Plus `$fetching`, created by `data-indicator:fetching` for the busy indicator (D8) —
UI bookkeeping, not view state.

Every one of these is also a URL query parameter, and the server stamps the canonical
query string on `#issue-grid[data-query]` for the `pushState` mirror (FR-033).

**Row selection is not a signal.** Each row carries
`data-class:selected="$gissue===<json-encoded id>"` — one attribute per row, zero
signals per row. Principle IV.2 bounds the signal count, not the attribute count.
