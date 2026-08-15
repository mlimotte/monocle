# Contract — the `bd` CLI, write half

Extends `specs/001-bd-issue-list/contracts/bd-cli.md`, which covers the read half and
the invocation rules (`:dir` selects the workspace, `--db` is never used, `--` guards
positional ids, `client/run` never throws). Everything there still holds.

**Verified against `bd` 1.0.3 on 2026-08-15**, in throwaway `bd init` workspaces.
Everything here was executed, not recalled. No write was tested against the user's own
tracker.

## Invocation rules that are new for writes

| Rule | Why |
|---|---|
| User text is passed as a **flag value**, never a positional and never interpolated into one argv string | cobra assigns the next argv element to the flag, so a value starting with `--` is consumed as the value — verified below |
| Ids keep the `--` terminator and `valid-id?` shape check | unchanged from 001 |
| Long-form values are length-checked against **64 KiB** before the call | the tracker's column limit; without the check a raw `Error 1105` reaches the user |
| No stdin | `--body-file` exists only for `description`/`design`; using it would mean two write paths for four identical fields (research D7) |

### Verified: a leading-dash value cannot smuggle a flag

```bash
$ bd update wt-bmc --title "--db=/tmp/evil.db" --json
[{ "id": "wt-bmc", "title": "--db=/tmp/evil.db", … }]
```

The title is stored verbatim. `--db` was **not** honoured.

### Verified: the 64 KiB ceiling

```bash
$ bd update wt-bmc --notes "$(python3 -c "print('x'*60000)")"    # OK
$ bd update wt-bmc --notes "$(python3 -c "print('x'*65535)")"
Error updating wt-bmc: failed to update issue: Error 1105: string 'xxx…' too long
```

60 000 characters succeed through argv, so `ARG_MAX` is not the constraint — Dolt's
`TEXT` column is. `--body-file -` hits the same wall at the same size.

## Commands Monocle depends on

### `bd update -- <id> <field-flag> <value> --json`

Sets one field. Monocle sends **only** the flag for the field being committed
(FR-002), so a concurrent change to any other field survives.

| Field | Flag |
|---|---|
| title | `--title` |
| status | `--status` |
| type | `--type` |
| priority | `--priority` |
| assignee | `--assignee` |
| estimate | `--estimate` (integer minutes) |
| description | `--description` |
| design | `--design` |
| acceptance | `--acceptance` |
| notes | `--notes` |
| add a label | `--add-label` |
| remove a label | `--remove-label` |

**The response is the SHORT record.** It carries `id, title, status, priority,
issue_type, owner, created_at, created_by, updated_at` and omits `labels`,
`acceptance_criteria`, `close_reason`, `closed_at`, `started_at`, `parent`.

**Consequence**: a write's own output cannot re-render the panel. Every write is
followed by `bd show --long --json -- <id>` (FR-003). This is a correctness
requirement, not a refinement.

**There is no `--owner` flag.** That is why owner is read-only (spec Assumptions).

### `bd close -- <id> --reason <text>`

Closes one issue and records why. **This is the only close path Monocle uses.**

| invocation | resulting `close_reason` |
|---|---|
| `bd close <id> --reason "superseded by the new plan"` | `"superseded by the new plan"` |
| `bd close <id>` (no reason) | `"Closed"` — a placeholder that looks like data |
| `bd update <id> --status closed` | **absent — no reason recorded at all** |

The third row is why FR-027 removes `closed` from the status editor: leaving it there
would make FR-022 unenforceable by construction, not merely unenforced.

A close the tracker refuses (unsatisfied gates, pinned) exits non-zero. Monocle shows
the refusal and **never retries with `--force`** (FR-028).

### `bd update -- <id> --status <non-closed>`

Reopens. The status editor offers every non-closed value, so reopening needs no
separate verb.

### `bd create --title <text> [--type --priority --description --assignee --labels] --json`

Creates in the workspace named by `:dir`. `--labels` takes a comma-separated list.
Defaults if omitted: `--type task`, `--priority 2`.

`--silent` prints only the new id; Monocle uses `--json` instead, because it needs the
id *and* has to re-read anyway.

### `bd statuses --json` / `bd types --json`

The accepted vocabularies (FR-014). Built-in statuses are `open, in_progress, blocked,
deferred, closed, pinned, hooked`; custom ones come from workspace config, which is why
the cache is keyed per workspace (FR-014a).

~0.24 s each, warm. Cacheable — configuration, not issue data.

## Behaviours to be aware of

| Behaviour | Consequence |
|---|---|
| Labels accept spaces (`--add-label "has space"`) | no character validation beyond non-blank |
| Adding a label the issue already has is not an error | FR-043 is bd's behaviour, not something Monocle must implement |
| `--body-file -` preserves the input verbatim, trailing newline included | irrelevant while D7 stands; would matter if stdin were adopted |
| Write errors arrive as prose on stderr with a non-zero exit | classified in `beads/client.clj`, never in a render path (decisions.md 2026-08-15) |

## What Monocle must NOT do

- **Never `bd update --status closed`** — records no reason (see above).
- **Never `bd close --force`** — a refusal is shown, not overridden (FR-028).
- **Never interpolate user text into a single argv string.** Values are separate argv
  elements; `babashka.process` runs without a shell, so there is no shell to quote for,
  and building one string would reintroduce the problem the vector avoids.
- **Never send a field the user did not edit** (FR-002).
