# Phase 0 — Research

Everything below was measured or read from source on **2026-08-15**, against `bd`
**1.0.3**, `../thread` (880 issues), and throwaway `bd init` workspaces for the write
tests. Nothing here is recalled; where a number appears, the command that produced it
is named. Writes were never exercised against the user's own tracker.

---

## Measured facts

### M1 — a leading-dash value is consumed as a flag's value, not re-parsed

```bash
$ bd update wt-bmc --title "--db=/tmp/evil.db" --json
[{ "id": "wt-bmc", "title": "--db=/tmp/evil.db", … }]
```

001's `--` terminator protects *positional* ids (decisions.md 2026-08-15, "bd's argv
and bd's prose both stop at the client boundary"). This confirms the other half:
cobra assigns the **next argv element** to a flag, so user text passed as `--title
<value>` cannot smuggle a flag, regardless of what it starts with.

**Consequence**: user-authored text is safe as a flag *value*. It is not safe as a
positional, and ids keep their `--` guard. No new escaping is needed — but nothing may
ever interpolate user text into a single argv string.

### M2 — long-form fields cap at 64 KiB, in the tracker, not in argv

```bash
$ bd update wt-bmc --notes "$(python3 -c "print('x'*60000)")"   # OK
$ bd update wt-bmc --notes "$(python3 -c "print('x'*65535)")"
Error updating wt-bmc: failed to update issue: Error 1105: string 'xxx…' too long
```

| length | via `--notes` (argv) | via `--body-file -` (stdin) |
|---|---|---|
| 1 000 | OK | OK |
| 16 000 | OK | OK |
| 60 000 | OK | OK |
| 65 535 | FAIL | FAIL |

The ceiling is Dolt's `TEXT` column (65 535 bytes), not `ARG_MAX` — 60 000 characters
through argv succeeded. Both channels hit the same wall.

**Consequence**: the spec's "very long text" edge case has a number. Monocle validates
length **before** writing and rejects with its own message; otherwise a raw
`Error 1105` string reaches the user. Because argv is not the binding constraint,
stdin is not required — see D7.

### M3 — `bd update --json` returns the SHORT record

The update response carries `id, title, status, priority, issue_type, owner,
created_at, created_by, updated_at`. It omits `labels`, `acceptance_criteria`,
`close_reason`, `closed_at`, `started_at`, `parent` — the same omissions `bd list` has,
which is why 001's `show-issue` passes `--long`.

**Consequence**: a write's own output cannot re-render the panel. FR-003's "re-render
from a fresh read" is therefore `bd show --long --json` after every write, not an
optimisation to skip.

### M4 — close reason, three paths, three different outcomes

| invocation | resulting `close_reason` |
|---|---|
| `bd close <id> --reason "superseded by the new plan"` | `"superseded by the new plan"` |
| `bd close <id>` (no reason) | `"Closed"` — a placeholder |
| `bd update <id> --status closed` | **absent** |

This is the measurement behind FR-022 (reason required) and FR-027 (closed removed
from the status editor). Re-recorded here because the plan depends on it: **the close
handler must call `bd close --reason`, never `bd update --status closed`.**

### M5 — labels accept spaces; type/status vocabularies are one cheap call each

`bd update <id> --add-label "has space"` is accepted. `bd statuses --json` and
`bd types --json` each return their full vocabulary in ~0.24 s (warm).

**Consequence**: label input needs no character validation beyond non-blank (FR-044),
and FR-014's "from the tracker, not hardcoded" is two cheap calls, cacheable per
FR-014a.

### M6 — `client/run` has no stdin channel

`beads.client/run` calls `p/process` with `{:dir :out :err}` and no `:in`. Feeding a
long-form field through `--body-file -` would require adding `:in` to `run`.

**Consequence**: see D7 — it is not needed, so `run` stays as it is.

---

## Decisions

### D1 — Signal names encode the issue id as hex

**Decision.** A per-editor signal is `<prefix>_<field>_<hex>` where `<hex>` is the
lowercase hex of the issue id's UTF-8 bytes:

```
ed_title_6d6f6e6f636c652d346a63     pending value
or_title_6d6f6e6f636c652d346a63     baseline (the CAS value, seeded __ifmissing)
pd_title_6d6f6e6f636c652d346a63     per-editor dirty flag
dcount                              page-wide count of dirty editors
```

**Rationale.** `thread`'s scheme is `<field>_<eid>` over numeric Datomic eids
(`thread/office/grid.clj`). Beads ids are not numeric — `monocle-4jc`,
`monocle-4mk.1` — and `$monocle-4jc` is **subtraction** in a Datastar expression, not
a signal reference. A naive `[^a-z0-9] → _` sanitiser collides: `a-b` and `a.b` both
become `a_b`, and bd's prefix is user-configurable, so a hyphenated prefix plus a
dotted child id makes that reachable rather than theoretical. Hex is unambiguous, is
a valid identifier tail, and needs no collision test.

**Cost.** ~2× the id length: `monocle-4jc` → 22 hex characters, so a three-signal
editor is ≈200 bytes of query string including JSON overhead — inside the
constitution's stated ~250 bytes/cell budget (Principle IV.2). A few dozen concurrent
editors stays well under any URL limit; that is the bound FR-048 requires be stated.

**Alternatives rejected.** Base32 (shorter, but a second alphabet to get right for one
saved character in three); a server-side id↔token table (a map that must live
somewhere, which is the server state Principle IV.2 exists to avoid for exactly this).

### D2 — The commit handler never parses a signal name

**Decision.** `POST /issue/field` carries `?id=…&field=…` in the query string
(URL-encoded, Principle VI). The handler computes the same three signal names D1
would produce and reads them out of the signals map. No `parse-pending-sig` regex.

**Rationale.** `thread` parses signal names because it batch-saves every dirty cell on
the page from one Save button. 002 commits **one editor at a time** (FR-005), so the
target is already named by the request. Dropping the parser drops the anchored-regex
constraint that forced field tokens to exclude underscores, and with it a whole class
of "the signal was named something the regex could mis-read" bug.

**Cost.** Signals still ride on every request, so the payload is unchanged; only the
server's reading of it is narrower.

### D3 — Transport, per interaction

| Interaction | Rung | Transport |
|---|---|---|
| Open an editor | (a) | `GET /issue/field` → `html-fragment`, morphs the field container |
| Cancel an editor | (d) then (a) | expression resets the pending signal to its baseline and clears the dirty flag, then `@get`s the read-only fragment |
| Commit a field | (a) | **SSE** `POST /issue/field` — patches the field element **and** clears that editor's signals in one response |
| Choose in a closed-set editor | (a) | same SSE commit; the choice *is* the commit (FR-005) |
| Close an issue | (a) | **SSE** `POST /issue/close` — patches `#issue-panel`, `#issue-grid`, and `#notice` together |
| Create an issue | (a) | **SSE** `POST /issue/create` — patches `#issue-panel`, `#issue-grid`, `#notice`, closes the dialog |
| Add / remove a label | (a) | **SSE** `POST /issue/label` — patches the label block |

**Rationale.** ui-conventions §4 already fixes this: reads are GET+html, writes that
patch elements *and* signals in one response are SSE. Every commit must clear its
editor's signals (or the next fragment re-applies a stale pending value), so every
commit is SSE. Cancel is the one case with nothing to write, so it stays a read.

**Cost.** SSE is new to this codebase — `dev.data-star.clojure/http-kit` is already a
dependency (deps.edn) but `web/datastar.clj` has no SSE helper yet. One is added
there, beside `html-fragment`, so the transport rule stays in one namespace.

### D4 — Conflict detection reuses `thread`'s CAS baseline

**Decision.** Opening an editor seeds `or_*` (baseline) and `ed_*` (pending) from the
stored value with `data-signals__ifmissing`. On commit the handler re-reads the issue
(`bd show --long`), compares the stored value against the submitted baseline, and
refuses on mismatch (FR-002a), rendering both values.

**Rationale.** `thread/office/grid.clj` already carries `orig_<field>_<eid>` described
in its own header as the "cas baseline", and its save pipeline sends
`{:eid :field :attr :orig :new :required?}`. The mechanism 002 needs exists and is
proven; only the batching around it differs.

`data-signals__ifmissing` — not plain `data-signals` — is what makes this legal under
Principle V.5 and ui-conventions §3: the prohibition is on a fragment *resetting* a
user's pending signals, and `__ifmissing` writes only when the signal is absent. It is
also what lets a re-opened editor keep an in-progress edit.

**Cost.** One extra `bd show` per commit (~0.06 s measured in 001). FR-002b already
states the honest limit: read-compare-write narrows the race, it does not close it.

### D5 — The notice region is a new shell element, `#notice`

**Decision.** `views/page-shell` renders `<div id="notice">` full-width directly below
the top nav, outside `#issue-grid` and `#issue-panel`. One function owns its stamp
(ui-conventions §3). Writes patch it by SSE; every ordinary navigation re-renders the
shell and so clears it (FR-009a).

**Rationale.** The nav is already the proof that shell-level elements survive fragment
morphs (`web/nav.clj` docstring). A notice inside either morph target would be
destroyed by the very close that produced it.

**Cost.** A third morph target to keep straight. Mitigated by giving it a renderer of
its own and no state beyond the message.

### D6 — Vocabulary caching lives in `:ui/state-store`, not a new component

**Decision.** `bd statuses` / `bd types` results are cached per workspace path in the
existing `:ui/state-store` (`web/kvstore`) under a namespaced key, with its TTL.

**Rationale.** Principle II wants components in `system/load-config`, but a memo table
for two cheap reads does not need its own component and its own lifecycle. The kvstore
is already in the graph, already TTL'd, already protocol-backed. FR-014a's per-workspace
keying falls out of the key.

**Cost.** `kvstore`'s docstring says it holds "server-owned transient UI state"; this
is tracker configuration, not UI state. The docstring must be widened in the same
change (Principle II.4). That is the honest price of not adding a component.

**Alternative rejected.** `:beads/vocabulary` as its own component — more graph for a
two-entry map, and the TTL logic would be duplicated.

### D7 — Long-form fields go through argv, not stdin

**Decision.** Every field is written with a flag value; `client/run` gains no `:in`
channel. Length is validated against 64 KiB before the call (M2).

**Rationale.** M2 shows argv handles 60 000 characters and the real ceiling is the
tracker's column. M1 shows a flag value cannot be re-parsed as a flag. `--body-file`
exists only for `description` and `design` — `notes` and `acceptance` have no file
variant — so using stdin would mean **two write paths** for four fields that are
otherwise identical, in exchange for nothing measurable.

**Cost.** If bd ever raises the column limit past `ARG_MAX`, this flips. The length
check is the place that would notice, which is why it is explicit rather than implied.

### D8 — Closing calls `bd close --reason`, and reopening calls `bd update --status`

**Decision.** Close is `bd close -- <id> --reason <text>`. Reopen is
`bd update -- <id> --status <non-closed>`. The status editor's option list omits
`closed` (FR-027).

**Rationale.** M4: the update path records no reason at all. If `closed` stayed in the
dropdown, FR-022 would be unenforceable by construction — not merely unenforced.

**Cost.** Two write verbs where the UI shows one field. The status editor's option
list is filtered in exactly one place so the omission cannot drift.

### D9 — JS glue gains its third item, and only its third

**Decision.** Add a `beforeunload` dirty guard keyed on `$dcount > 0`. In-page
navigation (row activation, panel dismiss, workspace switch, close) is guarded by a
**generated expression**, not glue: `$dcount > 0 ? confirm(…) && <action> : <action>`.

**Rationale.** ui-conventions §6 names the `beforeunload` dirty guard as a legitimate
glue item — browsers require `preventDefault` from a real listener, which no attribute
expresses. 001's glue header says a third item "is a design decision requiring a
docs/decisions.md entry, not an edit here", so this feature owes that entry
(Principle VIII). Everything else stays declarative: `confirm()` in a generated
expression is UI bookkeeping over a server-named signal, which Principle IV.4 permits.

**Cost.** The glue budget goes from two items to three, and `dcount` becomes a
page-level signal every editor must maintain. `dcount` is one signal, fixed size — it
does not scale with the data, so Principle IV.2 is untouched.

### D10 — New namespaces: rendering and writing are separated

**Decision.**

| Namespace | Job |
|---|---|
| `web/editors.clj` | **new** — signal naming (D1), editor controls per kind, the read↔edit swap, the conflict block. Rendering only; knows no bd. |
| `web/writes.clj` | **new** — the write handlers (field commit, close, create, label). Owns SSE responses and the re-read-and-re-render loop. |
| `beads/client.clj` | extended — `update-issue!`, `close-issue!`, `create-issue!`, `add-label!`, `remove-label!`, `statuses`, `types`. Argv construction stays at this boundary. |
| `web/views.clj` | extended — `#notice` in the shell; wire editors into the grid's title cell and the panel. |
| `web/issue_panel.clj` | extended — fields render through `editors/field` instead of `meta-row`. |

**Rationale.** Principle I.3 puts bd's argv in one namespace, and `client.clj` is
already that boundary (decisions.md 2026-08-15). Principle III keeps derivation on the
server but `issue_panel` is documented as "rendering only… no data access" — writes
must not land there. Splitting render (`editors`) from transport (`writes`) keeps both
testable without a running bd.

**Cost.** Two new namespaces on a small codebase. The alternative — editing inside
`views.clj` — would push it past 700 lines and mix a write pipeline into the page
renderer.

---

## Open items carried into implementation

- **`monocle-ri0` is held** (P3). FR-016d does not depend on it; if the list fetch is
  ever made cheaper, FR-016d's reasoning should be restated rather than assumed.
- **Long-form editor sizing** (FR-015 "a useful amount at once") is a CSS decision, to
  be made against real content with tokens, not guessed here.
