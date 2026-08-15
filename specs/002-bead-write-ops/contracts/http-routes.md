# Contract — HTTP routes, write half

Extends `specs/001-bd-issue-list/contracts/http-routes.md`. The existing routes (`/`,
`/grid`, `/panel`, `/issue/:id`, `/workspace/select`, `/workspace/add`, `/healthz`,
`/assets/*`) are unchanged.

**Route shapes compile at server start** — every route below needs `(reset)`, not a
namespace reload (ui-conventions §8).

## Morph targets

| id | Owner of its stamp | Patched by |
|---|---|---|
| `#issue-grid` | `grid/grid-shell` | list reads; the close and create writes |
| `#issue-panel` | `issue-panel/panel-shell` | panel reads; the close and create writes |
| `#notice` | `views/notice` — **new** | every write that reports an outcome |
| `#fld-<field>-<hex-id>` | `editors/field-shell` — **new** | that field's editor open, commit, and cancel |

`#notice` lives in the page shell, **outside** `#issue-grid` and `#issue-panel`, so a
close that dismisses the panel and refreshes the list does not destroy the message
explaining why (FR-009a).

`#fld-…` is per field per issue. Its stamp is built in exactly one function, including
the read-only state, the editing state, the invalid state, and the conflict state —
hand-copying it into any one of those is how a state silently stops updating
(ui-conventions §3).

## New routes

### `GET /issue/field` — open an editor

| | |
|---|---|
| Query | `id` (issue id), `field` (name from the data-model table), `ws` |
| Returns | `text/html` — the `#fld-…` element in its editing state |
| Rung | (a). Reads only. |

Seeds `ed_*` / `or_*` / `pd_*` with **`data-signals__ifmissing`** so re-opening an
editor that already holds an in-progress edit keeps it (research D1, D4). Plain
`data-signals` for these signals is prohibited (Principle V.5).

For an open-set field (assignee, label) this is where the suggestion read happens —
on the editor open, never on a render that offers no editor (FR-016b), and drawn from
the full issue set (FR-016e).

**Failure**: an unreadable workspace or a `bd` failure returns the field in its
read-only state with the failure named. An editor is never opened over an unknown value.

### `POST /issue/field` — commit one field

| | |
|---|---|
| Query | `id`, `field`, `ws` |
| Body | Datastar signals |
| Returns | **SSE** |
| Rung | (a) |

Reads only the three signals for this field; never parses a signal name (research D2).

| Outcome | `patch-elements!` | `patch-signals!` |
|---|---|---|
| written | `#fld-…` read-only, from a fresh `bd show --long` | clear `ed_*` `or_*` `pd_*`, decrement `dcount` |
| invalid | `#fld-…` editing + message | — (signals kept) |
| conflict | `#fld-…` conflict block, both values | — (signals kept) |
| failed / not-found | `#fld-…` editing + what failed | — (signals kept) |

**Only `written` clears signals.** Every other outcome leaves the user's text on
screen and editable (FR-004, SC-004).

### `POST /issue/close` — close with a reason

| | |
|---|---|
| Query | `id`, `ws` |
| Body | signals, including the typed reason |
| Returns | **SSE** |

| Outcome | Patches |
|---|---|
| closed | `#issue-panel` → dismissed; `#issue-grid` → refreshed under the same filter/sort/page; `#notice` → names the issue |
| refused / failed | the prompt only, reason intact. Panel **not** dismissed, list **not** refreshed (FR-028) |

Three elements in one response is the case SSE exists for; doing it as three GETs would
show the user three separate flickers and could interleave with a concurrent change.

Calls `bd close --reason` (contracts/bd-cli.md). Never `bd update --status closed`.

### `POST /issue/create` — create in the active workspace

| | |
|---|---|
| Query | `ws` |
| Body | signals: title, type, priority, description, assignee, labels |
| Returns | **SSE** |

| Outcome | Patches |
|---|---|
| created | dialog closed; `#issue-panel` → the new issue; `#issue-grid` → refreshed; `#notice` → names it, and says if it falls outside the active filters (FR-035) |
| invalid / failed | the dialog, every entered value intact, with what failed (FR-036) |

### `POST /issue/label` — add or remove one label

| | |
|---|---|
| Query | `id`, `ws`, `op` = `add` \| `remove`, and for `remove` only: **`label`** — the exact label text, **URL-encoded** |
| Body | Datastar signals. For `add`, the label value is the editor's pending signal; `remove` has no editor and so carries its value in `label` |
| Returns | **SSE** — patches the label block from the tracker's current labels (FR-045) |

The asymmetry is the affordance, not an oversight: `add` has an open-set editor with a
pending signal to read, while `remove` is a per-chip control with nothing open. `label`
**must** be URL-encoded — labels accept spaces (research M5), so an unencoded value is
wrong on the first label anyone writes with one, and Principle VI requires the encoding
regardless of what happens to parse today.

Removal requires the confirmation to have been given client-side before the request is
sent (FR-038); the server writes what it is asked to write. Adding is idempotent
because bd is (contracts/bd-cli.md).

## Rules that hold across every write route

| Rule | Source |
|---|---|
| Reads are `GET` + `text/html`; writes that patch elements **and** signals are SSE | ui-conventions §4 |
| **`contentType: 'form'` is never used** — it swaps the signals payload for form fields and silently loses pending edits | Principle V.6 |
| Ids in generated expressions are URL-encoded; signal seeds go through cheshire | Principle VI |
| A write is refused when the workspace is unreachable, with the workspace named | FR-007 |
| Every write is followed by a fresh `bd show --long` before rendering | FR-003 |
| No route accepts a field name outside the data-model table | FR-018/FR-019 |
