# Contract — the `bd` CLI

`bd` is Monocle's only data source. This file records exactly what Monocle depends on,
so a change in `bd` breaks against a written contract rather than against surprise.

**Verified against `bd` 1.0.3 on 2026-08-13.** Everything here was executed, not
recalled.

## Invocation

Every call is `babashka.process` with:

| Setting | Value | Why |
|---|---|---|
| `:dir` | the workspace's canonical path | `bd` resolves its workspace by walking up from cwd (research.md M1). This is the *entire* mechanism for workspace switching. |
| `:out` / `:err` | captured | stderr is part of the error surface (FR-005) |
| timeout | **10s**, then `destroy-forcibly` | FR-005a. Measured worst case is 0.55s, so this is a hang detector. |

`--db` is deliberately **not** used: it bypasses `bd`'s own resolution and would drift
from it.

`beads.client/run` returns a map, never throws:

```clojure
{:ok? true  :out <parsed-json>}
{:ok? false :kind :timeout|:exit|:parse
            :exit-code n :stderr "…" :cmd ["bd" "list" …]}
```

## Commands Monocle depends on

### 1. List issues

```bash
bd list --json [--all] [--status S] [--type T] [--priority P] [--assignee A] \
               [--label L] [--title-contains Q] [--sort K] [-r] [-n N]
```

Returns a JSON **array**; `[]` when nothing matches. **Empty fields are omitted from
each object**, so key presence varies per issue.

Flag semantics that Monocle's UI must describe accurately (FR-024c — `bd`'s behavior
is authoritative):

| Flag | Semantics |
|---|---|
| `--label` | **AND** — issue must carry *all* given labels |
| `--label-any` | **OR** — at least one |
| `--title-contains` | substring, **case-insensitive** |
| `--priority` | `0`–`4`, **0 = highest** |
| `--status` | comma-separated for multiple |
| `--all` | include closed; **default excludes closed** |
| `-n, --limit` | default 50, `0` = unlimited |
| `--sort` | `priority`, `created`, `updated`, `closed`, `status`, `id`, `title`, `type`, `assignee` |
| `-r, --reverse` | reverse the sort |

**There is no offset flag**, and there is no `started` sort key or computed column.

**The JSON is always flat.** `--tree` and `--pretty` change only human-readable output;
with `--tree`, `--flat`, or neither, the JSON is the same 24-key array with no
`children`. Monocle assembles the tree from `parent`.

**`--parent` accepts exactly one id.** `--parent "a,b"` returns an empty array — no
error, no warning. There is no way to fetch the children of several parents in one
call, which is why the tree needs the full set (FR-024a, research.md D11).

**`--no-parent` returns exactly the roots** (312 of 872 in `../thread`).

**Consequence for this feature**: the list path is a single
`bd list --all --json -n 0` per request; filters, sorts, and paging are applied
in-process to the assembled tree. The flag semantics below remain authoritative for
what each of Monocle's filters *means* (FR-024c) even though Monocle now implements
them itself.

### 2. Show one issue

```bash
bd show <id> --long --json
```

**`--long` is mandatory.** Without it, `bd show --json` silently omits
`acceptance_criteria`, `labels`, `parent`, `started_at`, `close_reason`, and
`closed_at` — verified by comparing key sets on `thread-biuh.5`.

Provides `dependents` (reverse dependencies), which `bd list` never reports. Expands
`dependencies`/`dependents` into **full records** carrying their own `description`,
`notes`, and `close_reason`; Monocle keeps only `id`, `title`, `status`, and
`dependency_type` (FR-031) and discards the rest at parse time.

Does **not** provide `comment_count`, `dependency_count`, `dependent_count`, or
`estimated_minutes` — those come from `bd list`. Neither command is a superset of the
other.

### 3. Comments

```bash
bd comments <id> --json
```

Returned `[]` for every issue sampled. **The populated shape is unverified** — see
research.md O1. Implement against the empty-array contract, render nothing when empty,
and confirm field names against the first real response via an integration test that
creates a comment in a scratch workspace.

### 4. Version (diagnostic only)

```bash
bd --version
```

Logged once at startup so version drift is diagnosable (research.md O2). Not used for
gating; no compatibility check is built.

## Workspace detection

A directory is a Beads workspace iff it contains a `.beads/` directory. Monocle checks
for that directory directly (FR-016) and does **not** shell out to `bd` to decide —
`bd context` would resolve by walking *up*, which would let a subdirectory of a
workspace register as a workspace of its own.

Once registered, reachability is re-derived on each read, and a `bd` failure against a
registered workspace is surfaced verbatim (FR-012).

## Failure modes Monocle must handle

| Mode | Detection | Surfaced as |
|---|---|---|
| `bd` not on `PATH` | launch-time probe in `bin/monocle`; `IOException` at runtime | startup error naming the missing command |
| Dolt shared server down | non-zero exit, stderr text | error state, stderr verbatim; Monocle never tries to start or repair it |
| Hang | 10s timeout | error state naming the timeout and the command |
| Unparseable output | JSON parse failure | error state; `:kind :parse` |
| Workspace vanished | `.beads/` missing on re-check | error naming the path, other workspaces still selectable |

An empty table is **never** an acceptable rendering of any of these (FR-005).
