# UI Conventions — the Datastar playbook

Monocle's UI is **server-rendered HTML + [Datastar](https://data-star.dev)**. There is
no SPA, no build step, and no client-side framework state. This document is the
standard; a new page should be *classification* onto the patterns below, not
invention. If an interaction doesn't classify, stop and extend this document first —
that's a design decision, not an implementation detail.

These rules are carried over from the `thread` project's playbook, where they were
arrived at the hard way. Where a rule reads as absolute, it is.

## 1. The decision ladder

Every interaction MUST be tried against this ladder **in order**, and stops at the
first rung that works. Custom JS requires the lower rungs to have been rejected for a
recorded reason.

| Rung | Mechanism | Examples |
|------|-----------|----------|
| a | **Server round-trip** (full page or fragment) | Sort / filter / pagination re-render a fragment; an "editor" is a server-rendered `<td>`; a dependent picker is a fragment endpoint |
| b | **Native HTML** | `<select>` / `<input>` / `<details>`, `<form>` GET fallback, `<a href>` fallbacks so middle-click and copy-link still work |
| c | **CSS** | Sticky headers, hover, dirty/conflict states, focus outline, `#status:empty { display:none }` |
| d | **Datastar attributes** | `data-bind`, `data-on:click`, `data-attr` mirrors, `data-effect` fetchers, small counters |
| e | **JS glue** (enumerated, justified) | See §6 |

Rung-(d) expressions may do **UI-state bookkeeping** (counters, flags, focus) but never
business logic or data derivation — domain values are only ever *moved* between signals
the server named, never computed client-side.

When a rung is skipped for a non-obvious reason, say why in a code comment.

## 2. State ownership — signals are messages, not state

**Every piece of state lives in the most authoritative, narrowest-lived home that can
hold it.** The client keeps only *this event's* message plus facts the server cannot
see.

| State | Home |
|---|---|
| Durable domain data | Beads (a `bd` write) |
| Transient server-owned state (selection, wizard step, expand/collapse) | `:ui/state-store` — `mlimotte.monocle.web.kvstore`, keyed by an envelope id |
| In-flight message (this event's payload) | a signal — a **small fixed** envelope (`$tabid`, `$selrow`, `$selon`) |
| Device fact the server can't know | a signal (viewport, scroll) |
| Per-element identity / rendered state | a DOM attribute / server-rendered HTML (`value="<id>"`, `checked`) |

MUST:
- Application state is **never** client-only.
- **A state store whose size grows with the data is a bug** — one signal (or hidden
  field) per row overflows the URL: every signal serializes into every `@get`
  (HTTP 414 in practice).
- Client state is momentary — overwritten by the next event, never a cache the server
  reads between requests.
- **Only the server knows signal names.** Any expression referencing a signal is
  generated server-side with the name inlined. JS glue must never reconstruct one.

Pattern for a per-tab envelope: seed `data-signals__ifmissing="{tabid: crypto.randomUUID()}"`
on a stable wrapper **outside** the morph target (stable across morphs, fresh per full
load). `crypto.randomUUID()` needs a secure context (https/localhost).

## 3. Fragments and morph targets

- **Stable ids everywhere.** Datastar morphs by element id (`getElementById(el.id)`) —
  **a fragment whose top-level element has no id silently no-ops.** Every fragment's
  top-level element(s) must carry the same id as what they replace.
- **One function owns each target's stamp.** The id/class/`data-query` attributes of a
  morph target are built in exactly one place — `grid/grid-shell` for `#issue-grid`,
  `issue-panel/panel-shell` for `#issue-panel` — including the states with no content
  to show (no workspace, unreachable, an error). Hand-copying the stamp into a state
  renderer is how the hardest-to-notice state ends up with the wrong id and silently
  stops updating.
- **Shared-renderer invariant.** The full page embeds the *same function's* output that
  the fragment endpoint returns. Never write a second renderer for the fragment.
- **Sibling targets agree.** When two targets can show the same condition (the grid and
  the panel both run bd in the workspace directory), they render the *same* block for
  it and apply the *same* guards. One condition must not get two diagnoses on one
  screen.
- **Position-independent view state.** Sort/filter/page state lives in signals owned by
  a shell *outside* the morph target; a control mutates the live signals then `@get`s
  the fragment. A baked-in `?page=2` freezes after the first morph.
- **URL reflects view state.** The server stamps its canonical query string on the
  fragment's `data-query` attribute; glue mirrors it into `pushState`; a
  `data-on:popstate__window` handler reparses `location.search` and refetches.
- **Signals ride on every fragment request** (Datastar sends them automatically), so
  the server can overlay pending edits when it re-renders. A fragment must **never**
  emit `data-signals` for pending/baseline signals — that resets the user's edits.

## 4. Transport rules

- Reads (fragments, editors): plain `GET` returning `text/html` —
  `mlimotte.monocle.web.datastar/html-fragment`.
- Writes needing element **and** signal patches in one response: SSE
  (`->sse-response`, `d*/patch-elements!`, `d*/patch-signals!`).
- `read-signals` handles both the muuntaja-consumed POST body and the GET `datastar`
  query param, and returns `{}` on malformed input.
- **`contentType: 'form'` is not used.** It swaps the signals payload for form fields,
  so a re-rendered fragment loses the pending-edit overlay (silent edit loss), and it
  keeps state in the DOM rather than on the server. Actions carry a small **envelope**
  of signals instead.

## 5. Security — generated attributes are JavaScript

Server-rendered Datastar expressions are **JS**, and hiccup's HTML escaping does not
protect the JS context (the browser un-escapes the attribute before Datastar evaluates
it). Therefore anything interpolated into an expression must be:

- **URL-encoded** (encode every query param — this is XSS-load-bearing, not cosmetic), or
- a server-computed **literal** (number/boolean), or
- a **signal reference**.

Never a raw stored or request value. Signal seeds go through
`cheshire/generate-string` (valid JSON is a safe JS-object subset) — never build seed
JSON by string concatenation. Inline `<script>` payloads must escape `</` as `<\/`.

**The JS context is not the only injection surface.** A request value that reaches
`bd`'s argv is parsed by a flag parser: bd (cobra) accepts flags in *any* position, so
`?issue=--db=/tmp/other.db` is a flag, not an id. Values that become argv go after a
`--` terminator and are shape-checked first (`client/valid-id?`) — and since Monocle
binds loopback with no auth, "only a local user can send that request" includes any web
page the user has open.

## 6. The JS glue budget

**At most one glue file** (`resources/public/js/`), and **every item in it is
enumerated in the file header and justified against the ladder**. Adding an item is a
reviewable decision, not a convenience. Legitimate items look like: keyboard/focus
bookkeeping, `pushState` mirroring (Datastar has no history primitive), and a
`beforeunload` dirty guard (browsers require `preventDefault` from a real listener).

Anything that renders data, derives a value, or owns state is **not** glue — push it to
the server.

## 7. Styling

- Every design value is a token in `resources/public/css/tokens.css`; `app.css` contains
  **no literals** (colors, spacing, sizes). Add the token first. The one exception is a
  `@media` breakpoint: media queries cannot read custom properties (those resolve
  per-element), so the value stays inline with a comment saying why.
- Component rules are grouped by component and scoped to a class hook so they can't leak.
- No inline `style=""` except genuinely dynamic values (computed positions, data-driven
  widths). State-dependent styling is a class + CSS, driven by `data-class`/`data-attr`
  when it tracks a signal.
- Base typography comes from Pico classless; Monocle's own layer sits on top.

## 8. Gotchas (hard-won elsewhere — believe them)

- **Datastar v1.0 colon syntax**: keyed attributes are `data-on:click`,
  `data-attr:disabled`, `data-on:popstate__window`, `data-init`. The RC-era dash forms
  (`data-on-click`) fail **silently** — no console error, the attribute is ignored.
  Exact-name attrs (`data-bind`, `data-text`, `data-class`, `data-show`, `data-signals`,
  `data-signals__ifmissing`, `data-effect`) are unchanged.
- **Keep the CDN bundle version paired with the Clojure SDK version** — both are pinned
  in `mlimotte.monocle.web.assets` / `deps.edn`.
- **Route-table closures compile at server start**: handler bodies hot-reload via var
  refs, but changing a route's shape/options needs `(reset)`.
- **Morph syncs `checked` by ATTRIBUTE, not property.** A user click dirties the
  `.checked` *property* only, so morphing onto a render whose attribute is also absent
  leaves the stale check. Fix: give the checkbox an id encoding identity **and** state
  (`id="sel-<id>-<0|1>"`) so any change forces a node *replace* instead of a morph — and
  re-render the whole scope on toggle so id == server truth. Same class of bug for any
  `checked` / `value` / `selected` you set client-side then re-render.
- **A residual in-flight flag locks the UI**: if `$saving` (or equivalent) gates
  interaction, every server-side outcome — success, conflict, error — must clear it.
- **Map literals with runtime-equal keys throw** `Duplicate key`: never build
  `{value1 :attr1 value2 :attr2}` from form values.
- **Keyed attributes that take no value must render an EMPTY value.** Hiccup
  renders a `true` attribute value XHTML-style (`data-indicator:fetching=
  "data-indicator:fetching"`), and Datastar v1 throws `KeyAndValueProvided` —
  which **halts attribute processing for the rest of the page**, silently
  killing every later `data-on:*`. Write `{"data-indicator:fetching" ""}`,
  never `true`.
- **Browsers restore form-control values on back/forward.** A control that
  *navigates* on change (the workspace `<select>`) needs `autocomplete="off"`
  on its form, or Back restores the page you left with the control showing the
  value you changed it TO — the old page wearing the new selection. Pair this
  with putting the context (workspace) in the query string, so a fetch issued
  from a restored page stays in that page's context instead of following the
  session cookie.

## 9. Master-detail: a list and a panel side by side

Added for feature 001 (the issue list + detail panel). §3 covers a page with **one**
morph target; this covers two that must stay in sync without either re-rendering the
other.

**The shape.** Three elements, one of which never morphs:

| Element | Owns | Fetched from |
|---|---|---|
| shell (never a morph target) | every view-state signal, the top nav | full page load only |
| `#issue-grid` | the list | `GET /grid?…` |
| `#issue-panel` | the open record | `GET /panel?issue=…` |

Both fragment endpoints return the **same function's** output that the full page
embeds — the §3 shared-renderer invariant applies to each target independently.

**Activating a row fetches only the panel.** It MUST NOT re-render the list. Two
reasons: a list re-render costs a second data round-trip for a click that changed
nothing in the list, and morphing the list risks moving the user's scroll position
under them.

**Selection marking is a `data-class` mirror, not a signal per row.** One signal holds
the open record's id; each row carries an expression comparing itself to it:

```clojure
[:tr {"data-class:selected" (str "$gissue===" (cheshire/generate-string id))}]
```

That is **one attribute per row and zero signals per row** — §2's rule bounds the
signal count, not the attribute count, because only signals serialize into every
request's query string. The id goes through `cheshire/generate-string` because the
expression is JavaScript (§5); raw interpolation of a stored value here is the exact
XSS §5 exists to prevent.

**The address carries both.** List state *and* the open record live in the query
string, so a reload or a shared link restores the whole view. This is §3's URL-sync
rule extended: the server stamps its canonical query string on the list target's
`data-query`, and the glue mirrors it — one `pushState` item, not two.

**Dismissing the panel is a state change, not a hide.** Clear the signal, morph the
panel to its empty state, and drop the record from the address. A CSS-only hide leaves
a stale record in the URL and in the DOM.

**Gotchas specific to this pattern:**

- **Switching the parent context (workspace, project, tenant) MUST clear the open
  record.** A panel showing a record from the previous context is a silent lie, and its
  id may not even exist in the new one.
- **The two targets can disagree.** If a filter removes the row whose record is open,
  decide deliberately: keep the panel (the record is still real) or clear it. Either is
  defensible; silently leaving a selected-row marker with no visible row is not.
- **A not-found record renders *in the panel*, not as an HTTP error.** The list must
  stay usable — same rule as §4's error handling.
