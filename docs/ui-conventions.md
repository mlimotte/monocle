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
| Transient server-owned state (selection, wizard step) | `:ui/state-store` — `mlimotte.monocle.web.kvstore`, keyed by an envelope id |
| View state a reload or a shared link must restore (sort, page, filters, **which subtrees are folded**) | the query string, mirrored by one signal each — see §11 |
| In-flight message (this event's payload) | a signal — a **small fixed** envelope (`$tabid`, `$selrow`, `$selon`) |
| Device fact the server can't know (viewport, scroll, **the clock**, **a pane width**) | a signal; `localStorage` too if it must outlive the load |
| Per-element identity / rendered state | a DOM attribute / server-rendered HTML (`value="<id>"`, `checked`) |

**Expand/collapse used to be listed as store state**; since 2026-08-16 it is view state in
the address instead (docs/decisions.md). The distinction is whether a reload should
restore it: if yes, it belongs in the query string; if it is genuinely per-tab and
un-shareable, it belongs in the store.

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
- **A one-shot inside a morph target must consume itself.** `data-init` runs when
  Datastar first sees an element and when its expression *changes*; a morph that
  re-delivers a byte-identical element preserves the node and runs nothing. So an
  element whose whole job is to fire once (see §13) ends its expression with
  `el.remove()` — after the `@get`, never before, since a fetch issued from a
  detached element has nobody left to own it. Without the removal the action fires
  the first time and then silently never again, and *which* repeat is broken depends
  on whether some unrelated render happened to change the markup in between.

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
- **Every color token carries both themes on one line**, as
  `light-dark(<light>, <dark>)`, resolved against the `color-scheme` declared in
  `tokens.css`. There is no second palette block to keep in step: a token added with one
  value is visibly half-written. Only a token whose value is not a color needs a rule of
  its own — today that is the select caret, whose stroke is baked into a data URI. See
  §12 for how the theme is chosen and stamped.

## 8. Gotchas (hard-won elsewhere — believe them)

- **Datastar v1.0 colon syntax**: keyed attributes are `data-on:click`,
  `data-attr:disabled`, `data-on:popstate__window`, `data-init`. The RC-era dash forms
  (`data-on-click`) fail **silently** — no console error, the attribute is ignored.
  Exact-name attrs (`data-bind`, `data-text`, `data-class`, `data-show`, `data-signals`,
  `data-signals__ifmissing`, `data-effect`) are unchanged.
- **…except the handful of plugins whose NAME contains a dash.** `on-interval`,
  `on-intersect`, `on-signal-patch` and `json-signals` are separate plugins, not keys of
  `on`: write `data-on-interval__duration.30s="…"`, and `data-on:interval` is the form
  that silently does nothing. When in doubt, grep the pinned bundle for `name:"…"` —
  that list IS the set of valid attribute names.
- **What the pinned bundle does NOT have**: there is no `data-persist` in v1.0.2. A
  preference that must outlive the page reads/writes `localStorage` from an ordinary
  expression (`data-init` in, the action that changes it out).
- **`data-style` takes either form**: `data-style="{'--x': …}"` for several properties
  (keys are kebab-cased for you) or `data-style:--x="…"` for one. A falsy value restores
  what the property was before Datastar touched it, so `''` means "back to the token".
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
- **A signal is CREATED by the first expression that reads it, so a seed below its
  reader is DEAD.** Datastar's signal object is a Proxy whose `get` trap writes `""`
  for a missing key. `data-signals__ifmissing` then sees the key present and seeds
  nothing — no console error, and the signal stays empty until some control assigns
  it. Hiccup sorts attributes alphabetically, so putting the seed on the same element
  does NOT save you: `data-attr:` sorts above `data-signals`. **Seed on `<body>`, via
  `page-shell`'s `:signals`** — the one element above every reader — and let
  `test-support/seed-order-violations` prove it on the rendered page. This cost a
  `?ws=` deep link its workspace on the first row click (monocle-102).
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

**The panel scrolls its own body; what says WHICH record it is must not scroll with
it.** The panel is a scroll container beside a list that is also scrolling — two scroll
positions, one of which can leave the reader looking at prose with no id above it, no
title, and no way out. Wrap the identity (id, title, the labels, the full-page link, the
dismiss) in one sticky strip at `top: 0`; do not stack several stickies with computed
offsets, which breaks the moment one of them wraps to a second line.

Two mechanics bite here, both measured rather than assumed:

- **A sticky box is pinned by its MARGIN box.** Pulling the strip up over the
  container's padding with a negative `margin-top` leaves a gap of exactly that size for
  the body to scroll through. Give the *strip* the container's top padding and set the
  container's to `0` instead — `:has(.sticky-child)` scopes that to the states that have
  one. Negative *horizontal* margins carry no such constraint and are the right way to
  full-bleed the opaque ground out over the side padding.
- **An overflow ancestor is the scrollport, even when it never scrolls.** The standalone
  full page relaxes the panel's `max-height` but left `overflow-y: auto` behind, so the
  strip stayed anchored to a container that had nothing to scroll and slid away. Hand
  the scroll back to the window (`overflow: visible`) on that surface.

The strip's `z-index` is its own token, above the body it covers and far below
`--mc-pop-z` — chrome that can hide a toast is chrome that eats a message.

**Pinned chrome declares its own height; everything below measures from that token.**
The top nav pins too, and the panel then has to clear it — a second offset, and a shorter
`max-height`. CSS cannot read one element's height into another's `top`, so the height is
a token (`--mc-nav-h`) and the bar carries it as its own `min-height`. That inverts the
fragile version: the number is not an observation of the bar that silently goes stale, it
is the bar's definition, and the layout it feeds cannot disagree with it.

Three things make that safe, and all three are load-bearing:

- **Round the token UP from the measured natural height.** Then the error is a hairline
  gap, never an overlap. (Measured 2.433rem, declared 2.5rem.)
- **Express it in `rem`, never `px`.** Pico scales the ROOT font size with the viewport
  — 16px to 21px here — so a px height is right at exactly one window width. Every input
  to the bar's natural height is rem-based, so the ratio holds: checked at each of Pico's
  steps, the peak is 2.477rem at the 16px end.
- **A pinned bar cannot have a gap above it.** Its container gives up its top padding
  (§ the margin-box rule above applies to the bar too), or the page scrolls through the
  strip left behind.

Where a surface pins *both*, the inner one takes the outer one's height as its offset:
the standalone issue page's identity strip sits at `top: var(--mc-nav-h)`, because there
the strip's scrollport is the window — the same window the nav is pinned to. In the split
view the strip's scrollport is the panel, which the nav never reaches, so `top: 0` is
right there. Same class, two offsets, and which one applies is a fact about the
scrollport, not about the element.

**Gotchas specific to this pattern:**

- **Switching the parent context (workspace, project, tenant) MUST clear the open
  record.** A panel showing a record from the previous context is a silent lie, and its
  id may not even exist in the new one.
- **The two targets can disagree.** If a filter removes the row whose record is open,
  decide deliberately: keep the panel (the record is still real) or clear it. Either is
  defensible; silently leaving a selected-row marker with no visible row is not.
- **A not-found record renders *in the panel*, not as an HTTP error.** The list must
  stay usable — same rule as §4's error handling.

## 10. Click-to-edit: a field that becomes its own editor

Added for feature 002 (bead write operations). §§1–9 describe a **viewer**; nothing in
them says how a rendered value becomes an editable one and back. This section does.
Carried over from `thread`'s office grid, which arrived at it the hard way; the three
places 002 departs from it are marked.

### The unit is one field of one record

Not a row, not a form, not a page. A field editor opens, holds one uncommitted value,
and commits or cancels on its own. **There is no page-level Save** — `thread` batches
every dirty cell behind one button; Monocle commits per editor (spec FR-005), so the
request already names its target and the server never has to work out what it is
writing.

### Signal naming — the server owns it, and it encodes the id

Three signals per open editor, plus exactly one page-level signal:

```
ed_<field>_<hex>    pending  — what the user has typed
or_<field>_<hex>    baseline — the stored value at open; the CAS value
pd_<field>_<hex>    dirty    — pending ≠ baseline, after normalisation
dcount              page-wide count of dirty editors (ONE signal, fixed size)
```

`<hex>` is the **lowercase hex of the record id's UTF-8 bytes**. It is not decoration:
record ids contain `-` and `.`, and `$monocle-4jc` is *subtraction* in a Datastar
expression, not a signal reference. A `[^a-z0-9] → _` sanitiser is not enough either —
`a-b` and `a.b` both collapse to `a_b`, and with a hyphenated id prefix plus a dotted
child id that collision is reachable, not theoretical. Hex is unambiguous, is a valid
identifier tail, and needs no collision test.

**Only the server generates these names** (§2's last rule, restated because this is
where it is easiest to break). The glue never reconstructs one; the commit handler
never *parses* one either — see the transport table below.

**The bound is what the user opened.** Editor signals are never seeded on render, only
when an editor is opened (FR-048). Three signals at ≈200 bytes of query string per open
editor, bounded by human effort, is the exception §2's "never one signal per row"
licenses — it does not scale with the data. `dcount` is one signal regardless.

### The field shell has four states, and one function stamps all four

`#fld-<field>-<hex>` is the morph target. **Read-only, editing, invalid, and conflict
are four renderings of the same shell**, built in exactly one function. This is §3's
"one function owns each target's stamp" applied at field granularity, and the failure
mode is the same one §3 warns about: hand-copy the stamp into the state you render
least often, and that state silently stops updating.

| State | Shows | Signals |
|---|---|---|
| read-only | the stored value + the edit affordance | none held |
| editing | the control, seeded from the stored value | all three |
| invalid | the control, the user's text, what is wrong | all three, **kept** |
| conflict | both values — the tracker's and the user's — and two ways out | all three, **kept** |

Only a successful commit clears the signals. Every failure path leaves the user's text
on screen and editable; a failed write that discards what was typed is the single worst
bug this pattern can have.

### Seeding: `data-signals__ifmissing`, never plain `data-signals`

§3 says a fragment must never emit `data-signals` for pending/baseline signals, because
re-emitting resets the user's edits. The editor fragment emits
**`data-signals__ifmissing`** for exactly those signals, which writes only when the
signal is absent and therefore cannot reset anything. That is what lets a re-opened
editor keep an in-progress edit.

**Plain `data-signals` for pending/baseline signals remains prohibited.** The modifier
is the whole difference; drop it and the edit "randomly" reverts on the next morph.

### Conflict detection is a CAS baseline, and it is honest about its limits

`or_*` is not a dirty marker — it is the value the editor was seeded with, and the
commit handler compares it against a **fresh read** of the record before writing. On a
mismatch the write is refused and both values are rendered for the user to choose
between.

This narrows the race; it does not close it. Where the store offers no
compare-and-set, a change landing between the read and the write still wins by arriving
last. **Never present the check as a guarantee, and never auto-retry a refused write.**

### Transport, per interaction

| Interaction | Rung | Transport |
|---|---|---|
| Open an editor | (a) | `GET` → `html-fragment`, morphs the field shell |
| Cancel an editor | (d) then (a) | expression resets pending to baseline and clears dirty, then `@get`s the read-only shell |
| Commit a field | (a) | **SSE** — patches the field shell **and** clears that editor's signals in one response |
| Choose in a closed-set editor | (a) | the same SSE commit; the choice *is* the commit |
| A write that dismisses or refreshes another target | (a) | **SSE** — every affected target in one response |

Every commit must clear its own signals, or the next fragment re-applies a stale
pending value — so **every commit is SSE**, and cancel, which writes nothing, is the
one that stays a read. This is §4's rule, not a new one.

**The commit request names its own target.** `POST …?id=…&field=…` carries the id and
the field in the query string (URL-encoded, §5); the handler recomputes the three
signal names and reads them out of the signals map. No signal-name parsing, and so no
regex whose anchoring quietly constrains what a field may be called.

### Outcome messages live in the shell, not in the fragment

A write that dismisses a panel or refreshes a list destroys the surface that would have
reported it. The notice region is therefore a shell element **outside every morph
target**, holding one message at a time, replaced or cleared by the next round-trip and
never expiring on a timer.

### Gotchas specific to this pattern

- **Blur neither commits nor discards.** Both behaviours get reported as data loss.
  Closed-set choosers are the one exception, and only because choosing *is* the
  explicit act.
- **A single-line editor that receives multi-line text collapses it in the editor**,
  visibly, before any commit — never silently at write time. A value the user never saw
  is exactly the silent mangling to avoid.
- **The affordance must be reachable from the keyboard.** Revealing an edit control on
  hover alone makes the field uneditable without a pointer; reveal on hover **or**
  focus, and reserve its space so the row does not reflow as it appears.
- **The dirty guard needs real JS** (§6): browsers require `preventDefault` from a
  genuine `beforeunload` listener. *In-page* navigation guards do not — those stay
  declarative, as a generated expression over `$dcount`.

## 11. Controls whose value is a set, and toggles the server pre-computes

Added 2026-08-16 (the status checkbox row, the tree collapse toggle, the panel resizer).
§§1–10 cover controls that carry ONE value. This covers the ones that carry a set, and
the general shape all three share.

### The client moves a value; it never works the next one out

A checkbox in a set-valued filter, or a +/− that folds a subtree, is still rung (a): the
control's expression assigns a **literal the server computed for that exact click** and
refetches. `status-checks` renders six boxes, each carrying the whole `status` param that
box's toggle produces; `tree-toggle` renders the whole `collapsed` list that fold
produces. Nothing in the browser adds to a set, removes from one, or canonicalises one.

This is §1's rule ("domain values are only ever *moved* between signals the server
named") applied where it is most tempting to break: set arithmetic in an attribute is
short, looks harmless, and puts a second implementation of the filter's meaning in a
place no test reaches.

### A set-valued param needs a spelling for "empty"

`status` means: blank → the tracker's default set; `all` → everything; a comma list →
those. Blank cannot also mean "nothing ticked" — it already means the *opposite* of
nothing. Give the empty selection its own token (`__none__`), chosen so the existing
predicate rejects it naturally rather than growing a special case.

### Set the checkbox id from identity AND state

`id="st-<value>-<0|1>"`. This is §8's morph rule, and a set-valued control is where it
bites hardest: every box in the row re-renders on every toggle, and the one the user just
clicked is the one whose `checked` property is already dirty.

### Position-independent view state extends to folds

A fold is view state, so it lives in the query string as one signal
(`$gcollapsed`, §2/§3), not per row. The renderer omits a collapsed node's descendants —
**never CSS**: the keyboard glue walks the rendered rows, so a hidden-but-present row
takes focus and shows nothing.

### A pane size is a device fact

Pointer capture (`setPointerCapture` on the handle) keeps `pointermove`/`pointerup` on
the one element, so a drag needs no window listener and no glue item. The width lands on
a CSS custom property via `data-style` — the data-driven width §7 licenses an inline
style for — set on a wrapper OUTSIDE both morph targets so it survives every fetch. End
the drag on `lostpointercapture`, not only `pointerup`: a pointer lost to a window switch
otherwise leaves the drag flag set and the handle resizing on hover. Give it arrow keys
and `role="separator"`; a control only a mouse can reach is not a control.

### A draft is still a set, and the round-trip is still the server's

Added 2026-08-18 (the new-issue form's labels). The rule above does not soften when
there is nothing to write to. A set being assembled *before* the record exists — the
labels on the new-issue form — is computed the same way: the client posts the value it
was handed, the server recomputes the whole set, and the response carries both the new
set (one signal) and the chips rendered from it. The temptation is stronger here
precisely because no write is involved and `$labels.split(',')` in the attribute looks
free; what it costs is a second implementation of the set's meaning, in the one place no
test reaches.

The corollary is that a control which discards such a draft **by clearing signals alone**
leaves the server-rendered chips behind. That is only honest if the surface re-renders
before it is seen again: the new-issue form is fetched when it opens, so a cancelled
draft's chips are replaced by the empty set on the way in.

### Picking from a suggestion list IS the commit

Added 2026-08-24 (the `＋ label` datalist). A `<select>` commits on choice (FR-005) and a
free-text field commits on Enter or ✓. A `<datalist>`-backed field is both at once, and
the half that is a chooser must behave like one: **choosing an offered value applies it,
with no second click.** Requiring the ✓ after a pick spends a click on a value the user
has already named.

The distinction is the *pick*, not the value — a label typed out by hand still waits for
Enter or ✓, even when the list happens to hold it, because the user is mid-word until
they say otherwise. Browsers report the difference on the `input` event: Chrome and
Safari deliver a datalist pick with no `inputType`, Firefox with `insertReplacementText`;
every keystroke and paste names its own (`insertText`, `insertFromPaste`, …). Guard on
both spellings, and confirm the value against the list's **own `<option>` elements** —
not an interpolated array of them, which would put stored label text into a generated
expression (§5). A browser that reported a pick as a keystroke would simply leave today's
✓ in place; the failure mode is the old behaviour, not a wrong write.

## 12. Values a user's config makes significant

Added 2026-08-16 (pinned labels). §§1–11 assume every value of a dimension is
interchangeable — one label is one label. This covers the case where the *user's config*,
not the data, says a few of them matter.

### The config is the only source, and it is read where the user can find it

Which values are significant cannot be derived: frequency and recency would guess, and
guess differently per workspace. The list is a setting in the user's own config file
(`local/monocle.json`, `pinnedLabels`), read on every request by
`workspace/read-config` and carried on the map `views/resolve-request` returns —
**never reached for from a renderer.**

Two rules the first attempt got wrong, both worth stating:

- **Put a hand-edited setting in the file the user would look in.** It first went to
  `local/env.edn`, the layered `file → env var → system property` mechanism that serves
  ports and timeouts. That mechanism is right for deployment knobs and wrong for
  something a person tunes: the file is undiscoverable, and a value read into a `def` at
  namespace load needs a restart to take effect.
- **If the app writes that file, it must rewrite only its own key.** Anything that
  regenerates the document from the fields it knows about erases the user's settings on
  an unrelated action, and the loss presents as *the setting never worked*.

### Significant values lead the chooser, in their own group

A chooser that lists them (the list's label filter `<select>`) puts them first in an
`<optgroup>` rather than merely at the top: position alone does not say *why* the first
two are first. The rest of the list follows in its own group, with a significant value
never repeated there. A group with no members is omitted, so the unconfigured case
renders exactly the flat list it rendered before — the whole feature is opt-in.

A significant value is offered **whether or not the data currently holds it**: a workflow
label with nothing on it is a question worth being able to ask. The consequence is that a
filter can now legitimately return zero rows.

**A `<datalist>` gets the ordering and not the grouping, and that is the whole reason to
prefer it anyway.** It has no `<optgroup>`, so significant values can only lead — but it
is attached to a text field that *also* accepts a value not in the list. Where the
control must take something new (adding a label), that one field is a strict superset of
a `<select>` beside it, and the two together read as two choosers for one job. Offer the
grouped `<select>` where the vocabulary is closed (a filter picks what exists); offer the
datalist field where it is open, and offer only it.

### A configured color is the §7 inline-style exception, and the ink is computed

The color is data from a user's file, so it cannot be a stylesheet rule. Write it as the
custom properties the component **already reads** (`--mc-pill-bg`/`--mc-pill-fg`), not as
`background`/`color`: the default appearance then stays a class rule, and the inline pair
wins by the ordinary cascade with no `!important`.

**Do not let the config choose the text color.** Compute it from the background's WCAG
relative luminance (a channel average puts white on `#ffff00`) and pick between two ink
tokens. A config file has no way to know it produced an unreadable pill, and any control
*inside* the colored element — a remove `×` — must take the same ink rather than the
component's default muted grey, which was chosen against the default background only.

### Validate the value where it enters, not where it renders

A color reaching a `style` attribute is a CSS injection surface, so exactly one function
(`labels/normalize`) turns the raw parsed value into something a renderer will trust, it
accepts hex and nothing else, and the renderer re-checks nothing. The parser hands the
value over RAW — validating in two places means one of them is eventually laxer. And
since the file is hand-edited, one bad entry is skipped rather than thrown on: a typo
must not blank the page. Anything a chooser can render (a
label name, a value text) is still ordinary escaped HTML — and still never interpolated
into a generated expression: the filter `<select>` moves the chosen value into a signal
the server named (§11), and the label field's `<datalist>` options are inert markup the
browser copies into the input, so no generated expression ever names a label at all.

### A setting that re-skins everything is still one attribute

Added 2026-08-16 (dark mode). `theme` (`"light"` / `"dark"` / `"system"`) is a second
setting in the same file, read off the same parse, normalized by one gate
(`theme/normalize`) — everything above applies unchanged. What is worth stating is how
little it touches:

**The whole mechanism is `data-theme` on `<html>`.** It selects the dark half of every
token AND flips Pico, whose dark rules the app would otherwise have to fight. No
namespace branches on the theme, no fragment carries it, no signal holds it. That only
works because §7 is actually true: one color literal in `app.css` would keep its light
value in dark mode, and exactly that one component would look wrong.

**A "follow the OS" option is spelled by the attribute being ABSENT.** Pico's auto rule
is `:root:not([data-theme])`, so `data-theme="system"` — the obvious spelling — silently
pins the page to light. `tokens.css` mirrors the same selector. This is why the gate
returns attributes to merge rather than a string to stamp: "no attribute" has to be
expressible.

**Default to what the app already looked like.** `"light"`, not `"system"`: a default
that repaints an unconfigured user's app when their OS flips is the surprise the setting
exists to put them in charge of.

**A configured color does not belong to a theme.** The pinned-pill ink pair
(`--mc-pill-ink-light` / `--mc-pill-ink-dark`) is the one pair that must NOT switch: a
`#f5c542` pill is still yellow in dark mode, so its ink is still dark. Those tokens name
a contrast against the *configured* color, not against the page — the same reason the
ink is computed rather than configured.

### A setting that removes what the page shows

Added 2026-08-16 (`hiddenFields`). A third setting in the same file, read off the same
parse, normalized by one gate (`issue-panel/normalize-hidden`) — everything above
applies unchanged. Two things are specific to a setting that *subtracts*:

**The vocabulary is a closed table, and it carries the synonyms.** `hideable` maps every
row the detail page renders to the extra spellings it answers to, and a name outside it
is skipped like an unusable pinned label. The synonyms are the point: someone editing the
file writes what they see on screen (`"Estimate"`, `"Close reason"`,
`"Acceptance criteria"`), not Monocle's field keys, and a setting that works only if you
guess the internal name is a setting that reads as broken.

**One name means every place that name appears.** `"dependents"` is both a `<dl>` count
and a list section; hiding one and not the other leaves the page saying `Dependents 1`
with nothing under it. Whatever the user is pointing at, they mean all of it.

**Hiding is presentation, and stops there.** A hidden field keeps its editor route and
its write path — the row is not rendered, the endpoint still answers. A config file that
decided what may be *written* would be a permission system wearing a preference's
clothes, and the first surprise would be a write refused with no visible reason.

## 13. Actions the view takes on its own

Added 2026-08-16 (single-match auto-open, the id jump, copy-id). §§1–12 describe things
a user asks for by operating a control. This covers the two that happen without one: a
view that decides it has already answered the question, and an action whose whole effect
is on the user's machine.

### A search that names a record is a jump, not a filter

When the search box holds a string that IS an id in the workspace (exact, case
insensitive, after a trim), that id becomes the entire predicate and **every other filter
is disregarded** — `query/id-jump` + `query/id-jump-pred`. Naming a record outright is an
unambiguous request for that record; the filters exist to find one you *cannot* name. The
case that forces it is the common one: the default status filter hides closed issues, and
pasting an id is exactly what someone does when chasing a closed one.

Two consequences worth stating:

- **Say that the filters are off.** The active-filter line is replaced, not appended to.
  A line reading `status=open` beside a closed issue the jump reached is a worse lie than
  no line at all.
- **Trim at the edge.** `views/view-params` trims every param, because the whole feature
  turns on an exact comparison and a pasted id arrives with space around it. Trimming
  where the value *enters* also keeps `%20` out of the canonical query string, which
  otherwise rides along for the rest of the session.

### One match is an answer — open it

A view narrowed to exactly one record (`query/sole-match`) opens it: the panel is what
the user was going to click anyway. The decision is the SERVER's — it holds the match
count and the id — and the client only moves that literal into the selection signal and
fetches the panel, the same two statements a row click runs (§1).

The mechanism is an invisible element inside `#issue-grid` carrying a `data-init`, and
it is subject to §3's one-shot rule: **it ends with `el.remove()`.** Opening the panel
does not re-render the list, so the element is still sitting there afterwards; dismiss
the panel, re-run the same search, and the morph delivers a byte-identical element that
runs nothing. Removing it makes the next delivery an insertion. This was found by trying
it in a browser, not by reading the code.

The server additionally omits the element when the sole match is already open, so the
common case costs no markup and no fetch. And the switch is `guarded-js`-wrapped like
every other panel change (FR-008): re-filtering with an editor open would morph the
panel away with the text still in it.

### An action with no server outcome reports in its own line

Copying an id to the clipboard writes nothing to the tracker, so it does not belong in
`#notice`. `#notice` holds the outcome of a *write* until the next round-trip replaces
or clears it and never expires on a timer (§10) — and a copy has no round-trip to be
replaced by, which makes this the one place a timer is the right way to clear a message.
It gets its own shell element (`#copied`), empty at rest and hidden by
`.copy-notice:empty` — rung (c), so no signal has to exist before the first frame.

- **Handle the failure path.** `navigator.clipboard.writeText` rejects (it needs a secure
  context and a focused document); a silent no-op is indistinguishable from a successful
  copy of the wrong thing, and the user finds out by pasting.
- **ALT is the free modifier on a row click.** Ctrl/Cmd/Shift already fall through to the
  row's real link (open in a tab, new window, select) — Alt is the one a browser gives no
  click meaning to, which is why it is the one available to take a new one.
- **A pointer-only action is not an action.** Alt+click costs a dense list row no space,
  so the list gets it and nothing else; the keyboard path is an ordinary `<button>` in
  the detail panel, where there is one record and room for one (§10's rule, and the same
  density argument the panel's always-visible pencil settles).

## 14. An append-only log

Added 2026-08-17 (the detail page's comments section). §10 covers a field that becomes
its own editor and §11 a control whose value is a set. A comment stream is neither: it
**replaces nothing**. Every rule below falls out of that one fact.

### No baseline, no conflict check — and here that is not an exemption

§10's CAS baseline compares the value the editor was seeded with against a fresh read.
An append has no seed: there is no stored value it is about to overwrite, so there is
nothing to compare and nothing a comparison could protect. Labels are *exempted* from
the baseline (FR-002a) because a set operation makes it unnecessary; a log has no
baseline to exempt.

The re-read after the write stays, and it is doing more work here than anywhere else in
the app. Elsewhere it is honesty — never show a value the tracker does not hold. A log is
the one surface a **second author** writes to, so the re-read is also how their entry
arrives; without it the user sees their own comment land in a conversation that has
silently moved on.

### No removal, because the tracker has none

`bd comments add` is the whole vocabulary — no edit, no delete. So the block has no
per-entry control, and none of the §12/US5 machinery a destructive action needs (a
confirmation that names its target, an asymmetry between add and remove). **Do not add a
UI affordance the store cannot honour**, and do not simulate one by hiding an entry: a
delete that only this app believes in is worse than no delete.

The same fact reaches the *writer*: text committed here cannot be taken back, which is
why nothing normalises it on the way in (see the pill below).

### Order is established by the parser, and needs a tiebreak

A log read out of order is wrong in a way nobody notices until the conversation stops
making sense, so the order is not taken on trust from the store — `issue/parse-comments`
sorts, once, covering every source shape.

**The timestamp alone is not enough.** bd reports `created_at` to the second (measured:
two comments added inside one second come back with identical stamps), so the sort needs
a second key. Comment ids are UUIDv7, whose leading bytes *are* the timestamp at
millisecond precision — `[created-at id]` orders within the second for free. Where a
store gives a monotonic id, use it; where it does not, say so rather than pretending the
order is total.

### Enter is data, so the keyboard commit is a chord

§10's single-line editors commit on Enter and its long-form ones do not, "so it commits
only through its explicit affordance". A comment box is long-form and *also* wants a
keyboard path — the whole interaction is typing. ⌘/Ctrl+Enter is that path, beside an
ordinary button; plain Enter inserts a newline, as it must, because line structure is
half of what a comment carries.

### A reveal that hides its own trigger has to hand over the caret

The add control sets a signal and disappears behind `data-show`. A pointer user then
clicks the box; a **keyboard user is left on a detached `<body>`** and has to tab forward
through the document to reach the thing they just asked for. So the affordance moves the
caret itself — `requestAnimationFrame(() => document.getElementById('<server-built
id>')?.focus())`, one frame late because focusing a `display:none` element fails
silently.

That is rung (d) doing focus bookkeeping, which §1 permits by name, and the id is
server-generated hex, so no request value enters the expression (§5). `autofocus` is NOT
the answer: it fires when an element is inserted, and this one was already in the DOM,
merely hidden.

### A convention inside the user's own text is display, and stays display

The author may open a comment with an all-caps keyword — `QUESTION:` (answer before
writing code), `GUIDANCE:` (a constraint, just follow it). Monocle renders that as a
pill. Three rules make it safe:

- **The vocabulary is open.** Any all-caps word reads as a pill; the two above are not a
  list in the code. A closed list silently drops the third word the user invents, and the
  user would have no way to tell that from a bug.
- **The parse is conservative in exactly one direction.** The colon must end the word
  (`URL:https://…` and `TODO:see#4` are not pills — a pill that swallows the start of a
  sentence is worse than none) and the word is length-capped, so a shouted clause ending
  in a colon stays prose.
- **Nothing is rewritten on the way in.** The prefix is stored verbatim and stripped only
  from the *rendered* body, so it appears once. Normalising at write time would be
  irreversible in an append-only store — and it would silently diverge from what `bd show`
  prints in a terminal, which is the other place this text is read.

### Density: a log is many blocks, so it cannot look like one

The long-form fields above it are single blocks that read as blocks — Pico's `<pre>`
surface suits them. Applied per entry, that same surface becomes one full-width box per
remark, and it buries the hairline that is meant to be separating them. The log flattens
it: no bullet, no box, one small chrome line (pill, author, time) and the text under it,
with the relation table's hairline between entries. Same argument as §9's relation
tables, one level down.

## 15. A filter the tracker computes, recomputed here

Added 2026-08-17 (the `ready` filter). §11 covers a filter whose value is a set. This
covers one whose value is a **derived fact about the whole dataset** — `bd ready`, which
is not a field on an issue but a join against every blocker's status.

### Derive it here, from the read the page already makes

The tempting move is to shell out to the tracker's own command and merge the answer in.
Don't, when the data is already in hand: `bd list --all --json` carries the dependency
EDGE records, so the whole graph arrives in the one read the tree already requires
(FR-024a). A second fork per render buys nothing and adds a failure mode where half the
page is fresh and half is not — the same trade `docs/decisions.md` records as HELD for
the closed-status split.

The condition for this is narrow and worth stating: **the derived filter must be a pure
function of the full set.** If it needed anything the list read does not carry, delegating
would be right.

### The tracker's output is the specification, not its documentation

`bd ready` documents itself as "open issues with no active blockers" and warns in the same
sentence that `bd list --ready` is NOT equivalent. Every word in that phrase turned out to
need measuring: `parent-child` edges do not block, a blocker stops blocking only when
CLOSED (`in_progress` still blocks), ephemeral wisps are excluded, and `deferred` needs no
rule because it is a status. Four of those five are invisible in the docs.

So the test that matters is not a fixture of expected ids — it is **an `^:integration`
test that runs the tracker's own command beside ours and compares the sets**
(`ready-pred-agrees-with-bd-ready`). A frozen fixture pins today's answer; the live oracle
catches the tracker changing its mind, which is the actual risk when reimplementing
somebody else's predicate.

### A filter that subsumes another must disable it, not silently outrank it

`ready` is open-only, so a status selection under it can only subtract from a set that is
already narrower. Three things follow, and all three are the same rule from different
sides:

- **The predicate replaces rather than composes.** `filter-pred` swaps the status
  predicate out; it does not AND them.
- **The control says so.** The status boxes render `disabled` and dimmed while `ready` is
  on. A live checkbox whose click does nothing is the worst of the three options; hiding
  the row is the second worst, because the set the user returns to becomes a surprise.
  Dimming keeps it readable. This is FR-007's "no affordance that cannot work" applied to
  a filter rather than to a write.
- **The active-filter line drops what it disregarded.** Listing `status=all` beside a view
  that ignored it is the same lie §13 forbids for the id jump, and it gets the same
  treatment: the line names what IS applied and says the rest is off.

What it does NOT subsume is everything else. `bd ready` itself takes `--assignee`,
`--label`, `--priority` and `--type`, so those keep composing — the surface mirrors the
tracker's own flag set rather than inventing a broader override.

### A flag needs a spelling, and an empty result is an answer

Like §11's empty set, a boolean param needs one canonical form: any non-blank value means
on, `view-params` rewrites it to `1` at the edge, and what leaves in the address is always
`ready=1`. `filter-params` carries `:flag? true` so the active-filter line prints the label
alone rather than `ready work1`.

**And "nothing is ready" is a real, common answer, not a filter mistake.** The generic
"filters are hiding every issue — clear filters" reads as an error to undo; a workspace
where every open issue is in progress or blocked deserves a sentence that says that. The
generic message returns as soon as another filter is also active, because then it is once
again true that a filter might be the problem.

### A default filter reads the request's SILENCE, not its values

Added 2026-08-24. `ready` is now the default view — the app opens on it. A default only
works if "unstated" and "off" are distinguishable, and for a flag whose off state is an
empty signal they look identical in the query string. So the rule reads **key presence
across the whole filter set**: a request that mentions no filter at all is unstated and
gets the default; one that mentions any filter is taken literally, blanks included. Every
toolbar fetch spells the full set (`signal-query-js`), so an untick is a statement and is
honoured.

Two consequences to accept deliberately, not discover:

- **The default belongs at the edge** (`view-params`), not in the page handler. The page,
  the grid fragment and the panel all parse the same request; a default in one of them is
  a view that disagrees with its own fragments.
- **The canonical address drops blanks, so a default comes back on a full page load.**
  That is what a default means, and the ON state is explicit in the address, so a shared
  link of the defaulted view is faithful. If an off state ever has to survive a reload,
  give the flag an explicit off spelling — the address is the view state (§3), and a
  cookie would put it somewhere the address cannot say.

## 16. A log the tracker keeps, on a page that fetches nothing

Added 2026-08-19 (the activity feed, `/activity`). §14 covers a log Monocle WRITES to.
This covers one the tracker keeps and Monocle only reads — where the source is a file
rather than a command, the coverage is partial, and the surface has no fetches at all.

### A file is a legitimate source when the tracker has no verb for it

Principle I.3 makes `bd`'s output the contract, and every other read here is a `bd`
invocation. `.beads/interactions.jsonl` is the exception with a reason: bd has no
workspace-wide history command, and `bd history <id>` answers a different question badly
— per-issue, a full snapshot at every database commit whether or not that commit touched
the issue, and a `Committer` hard-coded to `beads`. The file is the only place bd records
who changed what.

The exception costs nothing extra if it keeps I.3's shape: the path, the field names, the
parse and the ordering live in ONE namespace (`beads/activity`), never in a view, and a
read failure comes back as a value rather than an exception. What it must NOT become is a
second habit — a file read chosen because it is faster than the command that exists.

### A partial source states its gap on the page, not in a docstring

Measured against bd 1.0.3: this log records `status`, `priority` and `assignee`, and
nothing else — not title, description, type, labels, comments, or an issue being created.
A reader who takes a feed for "what happened" concludes a title edit never happened, so
the feed carries a one-line coverage note in its header, built from the same vector the
parser exports. **It renders on the empty state too**, which is the easiest one to
misread: "no rows" and "nothing happened" look identical without it.

The generalisation: when a surface is built on a source that covers part of what its name
implies, the missing part is content, not documentation.

### A bounded view names what it left out

A cap that says nothing reads as "this is all of it." The reader is told the total, the
number shown, and offered the uncapped view — and "uncapped" needs its own spelling in
the address (`?n=all`), for the same reason §11's empty set does. The count is of every
entry PARSED, never of the rows rendered; a total that shrank with the cap would make the
page lie in the one sentence meant to stop it lying. Lines that would not parse are
counted and shown as well: the log is machine-written, so a non-zero count means Monocle
is reading something it does not understand.

### A page with no fetches owns no signals — and still renders the shell's furniture

Every control here is an `<a href>`: the cap links, the issue links, the page links in the
bar. Nothing morphs, so there is no target id, no `data-query`, no `data-signals`, and
nothing in the JS glue. That is rung (a)/(b) doing the whole job, and a signal added to
avoid a page load would be inventing state to save a request that costs nothing.

But a page is not only its content. The nav's ＋ control is rendered on **every** page, so
its form has to be there too — a read-only surface still renders `#notice` and the
new-issue form, exactly as the standalone issue page does. An affordance in shared chrome
is a promise every page carrying that chrome has to keep.

### A link between pages carries the workspace

`?ws` pins the workspace on every fetch (docs/decisions.md 2026-08-13); a cross-page link
is the same problem with a worse failure. The session cookie is written ONLY by the
workspace selector, so a reader who arrived on a `?ws=` deep link and never touched it has
no cookie — and a bare `href="/activity"` would move them to the launch directory's
workspace from a link that claims only to change page. Every nav link and every control
that reloads the page carries the resolved workspace.

### A link between pages carries the VIEW too, when they share one

Added 2026-08-27 with `/graph`. `/` and `/graph` read the same filter params out of the
same query string, so the link between them carries the filters as well as the workspace —
otherwise "show me this set as a graph" means re-typing the filters that produced it.

Three parts, and each is doing something the others cannot:

- **The `pages` table says which surfaces share a view.** A fourth element per row, not a
  caller's argument, because it is a fact about the page: `/activity` reads `n` and
  nothing else, so handing it `?q=&status=…` is noise it ignores — and it would displace
  the `?ws=` pin it does need. This was caught by a test, not by reading the code.
- **The server-stamped `href` is the floor.** It is correct for the state the page was
  served in, and it is what a no-JS reader and a pre-hydration click get.
- **`data-attr:href` keeps it true.** The nav is rendered once per page load and sits
  outside every morph target, so a server-stamped href goes stale the moment a filter
  changes. The expression is `grid/signal-query-js`, the same one every fetch uses; `nav`
  interpolates only its own href literal and still names no signal.

**The ACTIVE entry carries nothing.** It is the view reset (§ the nav link that resets),
and that is now the visible difference between it and a neighbour holding state.

## 17. A page whose layout the server computes

Added 2026-08-27 for `/graph`. §§1–16 describe pages the browser lays out. This one the
server lays out, because the arrangement *is* the answer.

### Nodes are HTML; only the edges are SVG

The deciding argument is one line: **SVG has no text wrapping.** A node carries a clamped
title and label pills, and laying that out in `<text>`/`<tspan>` needs the server to know
font metrics for a proportional font at a root size Pico picks from the viewport — which
it cannot, and any approximation is right at exactly one window width. `<foreignObject>`
solves that and reintroduces everything else (Pico's classless rules and focus order
behave inconsistently inside it).

So the nodes are absolutely positioned `<a href>` elements over one `<svg>` that draws
only the edges. What that buys, all of it load-bearing:

- The panel-opening expression is reused **verbatim** — modifier clicks keep their browser
  meaning (§13's ALT rule included), and anchors are tab stops, so the keyboard path is
  free.
- **No JS glue item is added.** Glue item 1's row walk no-ops with no `.monocle-grid`
  rows and its Escape→`#panel-dismiss` half works document-wide; items 2 and 3 are
  id-agnostic. The header's "exactly THREE items" stays true.
- SVG earns exactly the edges: curved, arrowheaded, dashed strokes carrying no text.

Selection is §9's `data-class` mirror with no change: one attribute per node, zero signals.

### The geometry is DEFINED in Clojure and read back by the stylesheet

§9 made `--mc-nav-h` the bar's own declaration because CSS cannot read one element's
height into another's `top`. Here the constraint is stronger and points the other way:
**the server has to do arithmetic on the box** — ranks, columns, edge anchors — and it
cannot read a `rem` token out of `tokens.css`, because Pico picks the root font size from
the viewport and a `rem` token has no server-side px value at all. There is exactly one
place the number can live, and it is the Clojure `default-geometry`.

The stylesheet reads it back off the rendered element, written the way §12 writes a
configured colour — **as the custom properties the component already reads, never as raw
`width`/`height`** — so the default appearance stays a class rule and `app.css` holds no
graph geometry of its own. `tokens.css` carries the graph's **colours** as ordinary
`light-dark()` tokens and declares **no geometry fallback**: a fallback is precisely the
silently-stale observation this whole rule exists to prevent.

### Work in rem-units, and the coordinate space follows

The layout's numbers are rem, so `viewBox="0 0 W H"` over an element sized `W`/`H` rem
makes one SVG user unit exactly one rem. Two consequences that only appear on screen:

- **An unqualified `stroke-width: 1.5` paints a 1.5rem band**, not a hairline. Use
  `vector-effect: non-scaling-stroke` so the stroke and its dashes are device pixels
  again, independent of the coordinate space.
- **`markerUnits="userSpaceOnUse"` sizes the arrowhead in those units too.** A marker
  8 wide is an 8rem triangle. Size it in the same units as everything else (~0.55), and it
  then scales with the text, which is right.

### A clamp needs a box that is not a flex item

`-webkit-line-clamp` requires `display: -webkit-box`, and a flex item's display is
blockified to `flow-root` — so the clamp on the flex child itself silently does nothing,
and the text overflows its box. Put the clamp on an inner span. Found in a browser, not by
reading the CSS.

### The bound is groups, not beads

A cap that takes part of a group draws edges to nothing, and a bead's neighbours are the
reason it is worth looking at. Take whole groups until the budget is spent, take the first
one however big (rendering nothing is not a smaller answer), and name what was left out on
the page — §16's rule, applied to a different kind of bound.

### A second surface means a write must know which one it landed on

A write patches by element id, and **a patch whose id is not on the page silently
no-ops** (§3). The list's target does not exist on the graph, so without something the
close would leave the bead drawn exactly as it was, with no error anywhere. One fixed
signal (`$gview`), seeded by each page's shell, rides on every request like every other
signal and picks the renderer. It is never in the address: it is not view state, it is
which view.
