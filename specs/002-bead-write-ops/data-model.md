# Phase 1 — Data model

Monocle owns no durable data. "Model" here means: the field classification that drives
every editor, the transient shapes that exist between opening an editor and committing
it, and the validation rules the spec's requirements imply.

## 1. Issue fields — the classification that drives everything

The three classes come from the spec's Key Entities; the editor kind and write verb
come from research D7/D8 and the measurements in research M2–M5.

| Field | Class | Editor kind | Write | Validation |
|---|---|---|---|---|
| `title` | editable | single-line text | `update --title` | non-blank (FR-012); newlines collapsed in the editor (FR-016g) |
| `status` | editable | closed-set chooser | `update --status` | from `bd statuses`, **minus `closed`** (FR-027) |
| `type` | editable | closed-set chooser | `update --type` | from `bd types` (FR-014) |
| `priority` | editable | closed-set chooser | `update --priority` | P0–P4, a constant — `bd` reports no priority vocabulary (FR-014b) |
| `assignee` | editable | open set (suggest + free text) | `update --assignee` | any value; clearable (FR-016a) |
| `estimate` | editable | whole number | `update --estimate` | non-negative integer, clearable (FR-017) |
| `description` | editable | multi-line, monospaced | `update --description` | ≤ 64 KiB (M2) |
| `design` | editable | multi-line, monospaced | `update --design` | ≤ 64 KiB |
| `acceptance` | editable | multi-line, monospaced | `update --acceptance` | ≤ 64 KiB |
| `notes` | editable | multi-line, monospaced | `update --notes` | ≤ 64 KiB |
| `labels` | editable (set) | open set, one at a time | `update --add-label` / `--remove-label` | non-blank (FR-044); spaces allowed (M5) |
| `id` | read-only | — | — | — |
| `created-at` `updated-at` `started-at` `closed-at` | read-only | — | — | tracker-stamped |
| `due` `defer` | read-only | — | — | `bd update` accepts `--due`/`--defer`; FR-018 names both read-only and Out of Scope excludes editing them |
| `created-by` `owner` | read-only | — | — | no update flag exists for owner |
| `close-reason` | read-only after the fact | set by the close prompt | `close --reason` | non-blank (FR-022) |
| `comment-count` `dependency-count` `dependent-count` | read-only | — | — | derived |
| `parent` `dependencies` `dependents` `comments` | read-only | — | — | out of scope (FR-019) |

**Invariant (SC-007)**: every field `bd` accepts a value for appears in this table,
either with an editor or in a read-only row. A field added to `bd` and not to this
table is a gap the spec forbids.

`bd update` also accepts `--spec-id`, `--external-ref`, `--metadata`, and (on `create`)
`--skills` and `--context`. These are **not** rows here: they rest on Out of Scope's
"any tracker field the Requirements section does not name", which is the catch-all that
keeps SC-007 satisfiable without enumerating every flag `bd` will ever grow. The audit
task confirms this list against `bd update --help` rather than trusting it.

## 2. Field editor — transient, client-held, per field per issue

The one thing the client may hold across events (Principle IV.2's bounded exception).
Exists only between opening and committing/cancelling.

```
ed_<field>_<hex(id)>   pending value   — what the user has typed
or_<field>_<hex(id)>   baseline        — stored value at open; the CAS value (FR-002a)
pd_<field>_<hex(id)>   dirty flag      — pending ≠ baseline, after normalisation
```

`<hex(id)>` is the lowercase hex of the issue id's UTF-8 bytes (research D1). All three
are seeded together with `data-signals__ifmissing` when the editor opens, and cleared
together by the SSE commit response.

| Property | Value |
|---|---|
| Lifetime | editor open → commit or cancel |
| Size | ≈200 bytes of query string per open editor |
| Bound | what a person has actually opened (FR-048) — never seeded on render |
| Cleared by | the commit's `patch-signals!`, or the cancel expression |

**Dirty is computed against the baseline, not against "has been typed in"**, so an edit
typed and then hand-reverted counts as clean and does not trip the unsaved-edit guard.

### Page-level

| Signal | Purpose |
|---|---|
| `dcount` | count of dirty editors on the page. One signal, fixed size — drives the unsaved-edit guard (FR-008) and the `beforeunload` listener. |

## 3. Commit — the shape crossing the wire

`POST /issue/field?id=<url-encoded>&field=<name>` with the Datastar signals payload.
The handler reads only the three signals for that one field (research D2).

```clojure
{:id       "monocle-4jc"   ; from the query string, shape-checked by valid-id?
 :field    :title          ; from the query string, must be in the table above
 :pending  "the new value" ; from ed_*
 :baseline "the old value" ; from or_*
 :ws       "/abs/path"}    ; the active workspace
```

### Commit outcomes

| Outcome | Condition | Response |
|---|---|---|
| `:written` | validation passes, baseline matches stored | patch the field element from a fresh `bd show`; clear the three signals |
| `:invalid` | validation fails (blank title, bad estimate, >64 KiB) | patch the editor with the message; **keep** the signals (FR-004) |
| `:conflict` | stored ≠ baseline | patch the editor with the conflict block showing both values; keep the signals (FR-002a) |
| `:failed` | `bd` non-zero, timeout, or unparsable | patch the editor with what failed; keep the signals |
| `:not-found` | `bd` reports the id gone | patch the editor with the message; keep the signals |

Only `:written` clears signals. Every other outcome leaves the user's text recoverable
on screen — that is SC-004 stated as a state machine.

## 4. Close — a whole-issue action, not a field commit

```clojure
{:id "monocle-4jc" :reason "superseded by the new plan" :ws "/abs/path"}
```

| Outcome | Response patches |
|---|---|
| `:closed` | `#issue-panel` (dismissed), `#issue-grid` (refreshed, same filter/sort/page), `#notice` (naming the issue) |
| `:refused` | the prompt only — reason kept, panel not dismissed, list not refreshed (FR-028) |

The refresh re-runs the list query the address describes; it does not reset view state.

## 5. New-issue draft

Lives in the create dialog's own signals until submitted; discarded on cancel, kept in
place on failure (FR-036).

```clojure
{:title "…"      ; required, non-blank
 :type "task"    ; tracker default preselected
 :priority "2"   ; tracker default preselected
 :description "" :assignee "" :labels ["…"]}
```

## 6. Vocabulary — cached, per workspace

| Kind | Source | Cached | Why |
|---|---|---|---|
| statuses | `bd statuses --json` | yes, keyed by workspace path | tracker configuration, exempt under I.2 (FR-014a) |
| types | `bd types --json` | yes, keyed by workspace path | same |
| assignees in use | derived from a workspace read | **no** (FR-016b) | issue-derived; stale the moment anyone assigns |
| labels in use | derived from a workspace read | **no** (FR-016b) | issue-derived |

The two halves of this table are the distinction FR-014a and FR-016b exist to draw:
configuration may be cached, anything derived from issues may not.

## 7. Notice

```clojure
{:kind :ok|:warn :text "Closed monocle-4jc." }
```

At most one. Belongs to the shell, not to any fragment. Replaced or cleared by the next
round-trip; never expires on a timer (FR-009a).
