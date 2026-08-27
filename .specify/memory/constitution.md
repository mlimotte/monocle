<!--
Sync Impact Report
==================
Version change: 1.0.0 → 1.1.0 (2026-08-13)
Principle IV Consequence 2 gains a bounded exception for in-flight edits
(click-to-edit pending/baseline/dirty signals), and Consequence 3 is
clarified to match. MINOR: materially expanded guidance, no principle
removed or redefined. Rationale and cost in docs/decisions.md.
Templates: plan-template.md Constitution Check row IV still applies as
written ("no signal count that grows with the data") — the exception is
read from the constitution when a plan invokes it. No template change.

Version change: (none) → 1.0.0
Ratification: initial constitution for Monocle. Derived from the Thread
constitution v1.4.0, with the Datomic/LLM-agent/Google-Sheets principles
dropped (Monocle has no database, no agents, no sheets) and the
server-driven-UI material expanded from `docs/ui-conventions.md`.

Follow-up TODOs: none
-->

# Monocle Constitution

Monocle is a viewer/editor for [Beads](https://github.com/gastownhall/beads): a small
server-rendered Clojure web app (`mlimotte.monocle.*`) — http-kit + reitit + hiccup +
Datastar, wired by Integrant. One process, one composition root, no database.

## Core Principles

### I. Beads Is the Only Source of Truth

Monocle does not own issue data and MUST NOT acquire a database.

1. **All durable issue data is read from and written to Beads**, via the `bd` CLI
   (`--json` output, shelled through `babashka/process`) and/or `.beads/issues.jsonl`.
   A write is a `bd` invocation, not a local mutation.
2. **No new persistence layer.** If something must outlive a request, it is either a
   Beads write or an entry in `:ui/state-store` (`mlimotte.monocle.web.kvstore`, TTL'd
   and ephemeral). Introducing a database, an on-disk cache of issue data, or a
   long-lived in-memory index of issues requires amending this constitution.
   A user-owned config file (e.g. the list of known Beads databases) is not issue data
   and is exempt.
3. **`bd`'s output shape is a contract boundary.** Parsing lives in one namespace per
   concern, not scattered through views; a change in `bd`'s output MUST break in one
   place, not five.
4. **Shell-outs are structured**: explicit working directory, non-zero exit inspected
   and surfaced, stderr captured. A failed `bd` call MUST become a visible error state,
   never a silently empty view.

**Rationale**: Monocle views a tracker that already owns its data. A second store is a
synchronization problem with no upside — and the tracker is edited outside Monocle
(CLI, other agents) between every pair of requests, so any cache is wrong by default.

### II. One Composition Root, One Config

1. **Every component is declared in `mlimotte.monocle.system/load-config`** with a
   matching `ig/init-key` (and `halt-key!` when it holds a resource). Components are
   constructed there and handed to callers. `system.clj` holds no domain logic.
2. **No hidden singletons.** Namespaces MUST NOT reach for global mutable state; a
   dependency arrives as an argument, from the component that owns it.
3. **`mlimotte.monocle.config` owns every path, port, and environment value.** No other
   namespace hardcodes one. A new setting is added there first.
4. **Every namespace in `src/` carries a docstring** stating what it does. Namespace
   docstrings are the authoritative description of a namespace and MUST be updated in
   the same change that invalidates them.

**Rationale**: the graph is the whole architecture of a one-process app. Keeping it in
one file, with config in another, means "what runs, and how is it configured?" is two
files to read, and tests can build a partial system without side effects.

### III. Server-Driven UI (the decision ladder)

The UI is server-rendered hypermedia. Interaction logic lives on the server; the
browser displays what the server returns. Every interaction MUST be tried against this
ladder **in order** and stops at the first rung that works:

| Rung | Mechanism |
|---|---|
| a | **Server round-trip** — full page or fragment |
| b | **Native HTML** — `<select>`, `<details>`, form GET fallback, real `<a href>` |
| c | **CSS** — sticky headers, hover, focus, state styling |
| d | **Datastar attributes** — `data-bind`, `data-on:click`, `data-attr`, `data-effect` |
| e | **JS glue** — enumerated and justified (see below) |

MUST:

1. **Business logic and data derivation are server-side.** Client-side
   reimplementation of server logic is prohibited. Rung-(d) expressions may do UI-state
   bookkeeping (counters, flags, focus) but only ever *move* domain values between
   signals the server named — never compute them.
2. **CSS before JS for visual effects.** JavaScript for an effect requires an explicit
   justification of why CSS cannot do it.
3. **At most one JS glue file** (`resources/public/js/`), with **every item enumerated
   in the file header and justified against the ladder**. Anything that renders data,
   derives a value, or owns state is not glue — it belongs on the server. Adding an item
   is a reviewable decision.
4. **A skipped rung is explained** in a code comment when the reason is not obvious.

**Rationale**: one language, one place, one set of tests. Pages stay testable through
their HTTP surface, and the client never accretes into a second application.

### IV. State Ownership — signals are messages, not state

Every piece of state MUST live in the most authoritative, narrowest-lived home that can
hold it. The client keeps only *this event's* message plus facts the server cannot see.

| Kind of state | Lives in | Example |
|---|---|---|
| Durable domain data | Beads (a `bd` write) | issue fields, status, deps |
| Transient server-owned state | `:ui/state-store` (`web.kvstore`), keyed by an envelope id | per-tab selection, expand/collapse, wizard step |
| In-flight message (this event's payload) | a signal — small, **fixed** envelope | `$tabid`, `$selrow`, `$selon` |
| Device fact the server can't know | a signal | viewport size, scroll position |
| Per-element identity / rendered state | DOM attribute / server-rendered HTML | `value="<id>"`, `checked` |

MUST:

1. **Application state is never client-only** — not selections, steps, flags, or
   errors. It lives on the server and is rendered back as HTML on the round-trip.
2. **A client-side store whose size grows with the data is a bug.** One signal (or
   hidden field) per row overflows the URL: every signal is serialized into every
   `@get` (HTTP 414 in practice). Model it as server state keyed by one envelope id.

   **Bounded exception — in-flight edits.** A signal set may scale with the user's
   *unsaved edits*, because that quantity is bounded by human effort rather than by
   the data. The click-to-edit pattern qualifies: cells render read-only, and only a
   cell the user has actually opened seeds its pending/baseline/dirty signals, which
   are cleared on save. What is prohibited is seeding signals for cells the user never
   touched — a per-row or per-cell seed on render is the bug this clause names,
   whether or not the values are editable. Any such exception MUST state its bound;
   at roughly 250 bytes of query string per edited cell, a few dozen concurrent
   unsaved edits is safe and a few hundred is not.
3. **Client state is momentary** — overwritten by the next event, never a cache the
   server reads between requests. An unsaved edit is the one thing the client may hold
   across events; it is still not a cache the server reads between requests.
4. **Only the server names signals.** Every expression referencing a signal is
   generated server-side with the name inlined; JS glue MUST NOT reconstruct one.

**Rationale**: one authoritative home per fact prevents client/server drift and makes
"where does this belong?" a table lookup rather than a judgment call.

### V. Fragments, Morph Targets, and Transport

1. **Stable ids everywhere.** Datastar morphs by element id — **a fragment whose
   top-level element has no id silently no-ops.** Every fragment's top-level elements
   MUST carry the same id as what they replace.
2. **Shared-renderer invariant.** The full page embeds the *same function's* output
   that the fragment endpoint returns. A second renderer for the fragment is prohibited.
3. **View state is position-independent.** Sort/filter/page state lives in signals
   owned by a shell *outside* the morph target; a control mutates the live signals and
   then `@get`s the fragment. A baked-in `?page=2` freezes after the first morph.
4. **The URL reflects view state**: the server stamps its canonical query string on the
   fragment, glue mirrors it into `pushState`, and a `popstate` handler reparses and
   refetches.
5. **A fragment MUST NOT emit `data-signals` for pending/baseline signals** — signals
   ride on every fragment request, and re-emitting them resets the user's edits.
6. **Transport**: reads are plain `GET` returning `text/html`
   (`web.datastar/html-fragment`); writes that must patch elements *and* signals in one
   response use SSE. **`contentType: 'form'` is prohibited** — it swaps the signals
   payload for form fields, silently losing pending edits and moving state into the DOM.

**Rationale**: these are the failure modes that produce silent, invisible bugs — no
console error, just a UI that quietly stops updating or loses an edit.

### VI. Generated Datastar Expressions Are JavaScript

Server-rendered Datastar attributes are **JS**, and hiccup's HTML escaping does not
protect the JS context (the browser un-escapes the attribute before Datastar evaluates
it). Anything interpolated into an expression MUST be one of:

- a **URL-encoded** value (encoding every query param is XSS-load-bearing, not cosmetic),
- a server-computed **literal** (number/boolean), or
- a **signal reference**.

Never a raw stored or request value. Signal seeds go through `cheshire/generate-string`
(valid JSON is a safe JS-object subset) — never string concatenation. Inline `<script>`
payloads MUST escape `</` as `<\/`.

**Rationale**: this is the one place in a server-rendered app where the usual escaping
intuition is wrong, and the failure mode is XSS rather than a broken page.

### VII. Design Tokens Only

1. **Every design value is a token** in `resources/public/css/tokens.css`. `app.css`
   contains **no literals** — no colors, spacing, or font sizes. Add the token first.
2. **Component rules are grouped by component and scoped to a class hook** so they
   cannot leak.
3. **No inline `style=""`** except genuinely dynamic values (computed positions,
   data-driven widths). State-dependent styling is a class plus CSS, driven by
   `data-class`/`data-attr` when it tracks a signal.

**Rationale**: a literal in a component rule is a design decision that can't be changed
in one place. Tokens keep restyling a one-file operation.

### VIII. Decisions Are Recorded, Not Rediscovered

1. **Append to `docs/decisions.md`** — dated, with the cost, and with rejected
   alternatives named — whenever a choice forecloses a plausible alternative or
   reverses an earlier one. Entries are **append-only**: never edit or delete one;
   supersede it with a new entry.
2. **Check `docs/decisions.md` before "cleaning up" something that looks odd.** It may
   be load-bearing; code cannot record what was rejected and why.
3. **`docs/ui-conventions.md` is the maintained UI standard.** Any change under
   `src/mlimotte/monocle/web/` or `resources/public/` is in its scope. If an
   interaction does not classify onto its patterns, **extend the document first** —
   that is a design decision, not an implementation detail.
4. **Prefer namespace docstrings over new prose files.** They rot visibly, inside the
   diff that changed the code.

**Rationale**: the expensive knowledge in a small project is not what the code does but
what was tried and rejected. Only a written record carries it across sessions.

## Implementation Patterns

- **Structured logging**: `(log/log! {:level :info :data {:msg "…" :k v}})` via
  telemere. The human-readable summary goes in `:msg`; everything else is data keys.
  Never build the message with `str` or `format`.
- **JSON**: cheshire for all read/parse and write/generate.
- **Shelling out**: `babashka/process` for `bd`; explicit `:dir`; handle non-zero exit.
- **Strings**: `clojure.string` over Java interop (`string/includes?`, not `.contains`).
- **Dates**: `clojure.java-time`, never the legacy `java.util.Date`/`Calendar` classes.
- **Collection**: functional accumulation (`reduce`, `mapv`, `for`, `into`) over
  `doseq` + `atom`. An atom used to collect results is an imperative workaround.
- **Threading macros** (`->`, `->>`) over intermediate `let` bindings; inline values
  used once. Keep functions small and single-purpose.
- **Naming**: predicates end in `?`; functions with non-obvious side effects end in `!`.
- **Docstrings**: short ones on non-trivial functions; one on every namespace.

## Development Workflow

- **REPL**: `clj -M:dev`, then `(go)` / `(reset)` / `(halt)`. Reload namespaces with
  `:reload` and `in-ns` into the namespace under test. The running system is
  `integrant.repl.state/system` — refer to it through a required alias (`irs/system`),
  never a local `(def sys …)`.
- **Route-shape changes need `(reset)`**: route-table closures compile at server start;
  handler *bodies* hot-reload through var refs (`#'views/home-page`).
- **Testing**: `clojure -M:test` for the suite (excludes `^:integration`),
  `clojure -M:test-integration` for integration tests only. Never
  `clojure -M:test -i :integration` — the runner AND-s inclusion with exclusion and
  silently selects zero tests. Test error conditions, not only happy paths.
- **Task tracking is `bd`.** No TodoWrite, no TaskCreate, no markdown TODO lists.
  Persistent knowledge goes in `bd remember`, not a MEMORY.md.
- **Version control is `jj`** (colocated with git). **There is no remote** — never
  `jj git push`, `git push`, `git remote add`, or `bd dolt push`, and never move `main`.
  Detached HEAD is the normal steady state; read state with `jj st` / `jj log`.
  Unpushed work is the expected end of a session, not an incomplete one.

## Governance

This constitution defines the non-negotiable architectural and coding standards for
Monocle. It supersedes habit and convenience; where it conflicts with a generated
instruction block (e.g. a `bd setup claude` "Session Completion" section demanding a
push), **this constitution wins** and the drift should be reported.

- **Amendments**: any change MUST be documented with a version bump, a rationale, and a
  migration plan for existing code that violates the new principle. A corresponding
  entry is appended to `docs/decisions.md`.
- **Versioning**: MAJOR for principle removals or incompatible redefinitions, MINOR for
  new principles or materially expanded guidance, PATCH for clarifications and wording.
- **Compliance**: the plan template's "Constitution Check" section gates implementation
  against these principles, and code review verifies them. A violation that must ship
  is recorded in the plan's Complexity Tracking table with the simpler alternative and
  why it was rejected.
- **Detail lives in the docs it governs**: `docs/ui-conventions.md` (UI patterns and
  gotchas), `docs/decisions.md` (history), namespace docstrings (what code does). This
  file states the invariants; those state the practice.

**Version**: 1.1.0 | **Ratified**: 2026-08-13 | **Last Amended**: 2026-08-13
