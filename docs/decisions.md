# Decisions

Append-only. One entry per decision that forecloses a plausible alternative or reverses
an earlier one. Never edit or delete an existing entry — add a new one that supersedes
it. Record what it costs, not just what was chosen.

---

## 2026-08-13 — Scaffold: server-rendered Datastar, no database, no remote

**Decided.** Monocle is a server-rendered Clojure web app (`mlimotte.monocle.*`):
http-kit + reitit + hiccup + Datastar, wired by Integrant, with telemere for logging.
No database: Beads data is read from the `bd` CLI / `.beads/issues.jsonl`. The only
persistent-ish component is `:ui/state-store`, an in-process TTL KV store for
server-owned transient UI state.

**Why.** It is a viewer for a tracker that already owns its data; a second store would
be a synchronization problem with no upside. The Datastar/server-rendered stack and its
conventions (`docs/ui-conventions.md`) are carried over intact from the `thread`
project so the two don't need two sets of habits.

**Cost.** Every interaction pays a round-trip; genuinely offline-capable or
high-frequency-local UI would need a rethink. Reading Beads through the CLI means
Monocle inherits `bd`'s output shape and latency.

**Also decided.** Git repo with **no remote**, driven through `jj`; `bd` runs with
`no-git-ops: true` and a shared Dolt server, matching `thread`. Nothing pushes.

---

## 2026-08-13 — UI conventions stay documented, not hook-enforced

**Decided.** `docs/ui-conventions.md` is surfaced by pointers only: the CLAUDE.md
section (which lists what each § covers, so a session can tell when it's relevant) and
the `ui-*` bd memories injected at `bd prime`. No enforcement mechanism.

**Rejected:** a PreToolUse gate that denied the first edit per session under
`src/mlimotte/monocle/web/` or `resources/public/` until the playbook was read. It was
built and tested, then removed unbuilt — `thread` carries the same conventions with
pointers alone and agents follow them fine, so the gate bought no observed compliance
for a blocked tool call per session and a path pattern that would silently go stale as
UI surfaces move (mlimotte, 2026-08-13).

**Cost.** Compliance rests on the pointers being read. If UI rules start getting
violated in practice, that's the signal to revisit — the mechanism is cheap to rebuild.

**Also decided.** No project-level `SessionStart`/`PreCompact` → `bd prime` hooks: the
user-global settings already run them (guarded by `hook-interactive-only`), and Claude
Code unions hooks across scopes, so a project copy only doubles the ~12.8k-token prime.
`bd init` re-adds them on each run; they get deleted again.

---

## 2026-08-13 — Constitution ratified (v1.0.0); speckit scaffolded

**Decided.** `.specify/memory/constitution.md` is the binding statement of Monocle's
architectural invariants, ratified at v1.0.0. Eight principles: Beads is the only
source of truth (no database); one composition root + one config; the server-driven-UI
decision ladder; state ownership; fragment/morph/transport rules; generated Datastar
expressions are JavaScript; design tokens only; decisions are recorded. The speckit
scaffold (`.specify/templates`, `.specify/scripts`) was copied from `thread`, and
`plan-template.md`'s Constitution Check was replaced with concrete per-principle gates
plus Monocle's real source layout in place of the generic Option 1/2/3 tree.

**Why.** Derived from `thread`'s constitution v1.4.0 so the two projects share one set
of habits. Thread's Datomic principles (pull patterns, schema governance), its LLM
agent/prompt pattern, its Google Sheets rule, and its portal-visual-independence
principle were **dropped** — Monocle has none of those. The UI and state-ownership
material was kept and expanded from `docs/ui-conventions.md`, since that is the part
that actually governs day-to-day work here.

**Cost.** Two documents now cover UI rules: the constitution states the invariants,
`docs/ui-conventions.md` states the practice and the gotchas. They can drift; the
constitution defers to the conventions doc for detail, and amendments must touch both.
Banning any cache of issue data (Principle I.2) means every view pays a `bd`
round-trip — if that becomes a latency problem, it is an amendment, not a quiet fix.

---

## 2026-08-13 — Constitution 1.1.0: in-flight edits may scale the signal set

**Decided.** Principle IV.2 ("a client-side store whose size grows with the data is a
bug") now carries a bounded exception: a signal set MAY scale with the user's *unsaved
edits*, because that quantity is bounded by human effort rather than by the data. This
licenses `thread`'s click-to-edit grid pattern — cells render read-only, and only a cell
the user opens seeds its pending/baseline/dirty signals, which are cleared on save.

**Why.** The rule exists to stop the URL from overflowing (HTTP 414), and the failure
mode it targets is a per-row seed on *render*, where cost scales with the query. Edits
are typed one at a time; a few dozen concurrent unsaved cells is a few kilobytes of
query string. Verified against `thread/src/thread/office/grid.clj` before amending:
`render-grid` calls `read-cell` for every cell and seeds nothing; `editor-cell` is a
separate per-cell endpoint, and `clear-signals-patch` drops the signals on save
(mlimotte's call, 2026-08-13).

**Cost.** The clause is a judgment boundary rather than a bright line, so it can be
argued with. Mitigation: an exception MUST state its bound, and the ~250 bytes/cell
figure is written into the principle so "a few dozen safe, a few hundred not" is
checkable rather than felt. If a future feature seeds editors for a whole page at once,
that is the prohibited pattern again, not this exception.

**Rejected:** redesigning editing around a server-side envelope (pending edits in
`:ui/state-store` keyed by tabid). It would have kept IV.2 absolute, at the price of a
server round-trip per keystroke-batch and rebuilding machinery that already works.

---

## 2026-08-13 — Feature 001: `bd` is the query engine; the panel fetches alone

**Decided.** Three choices for the read-only issue list (`specs/001-bd-issue-list/`),
all recorded in that feature's `research.md` with the measurements behind them.

**1. `bd` filters and sorts; Monocle only computes what `bd` cannot.** Every filter in
the spec already exists as a `bd list` flag (`--status`, `--type`, `--priority`,
`--assignee`, `--label`, `--title-contains`) as does every sort key except one. Monocle
builds flags and delegates. It falls back to `bd list --all -n 0` plus in-process
sorting **only** for the status-aware date column, which has no `bd` equivalent (no
`started` sort key, no computed columns).

*Why.* Measured on `../thread` (869 issues): a delegated query costs 0.07s; the full
fetch costs 0.55s and 2.4 MB. Under FR-004 (no cache) the full fetch would otherwise
repeat on every click, eating most of the 2s budget before rendering starts.

*Rejected:* always fetching everything (one uniform path, but 2.4 MB parsed per
interaction), and a short-TTL cache (fastest, but contradicts Principle I and
reintroduces the staleness the freshness criterion exists to prevent).

*Cost.* Two paths that must agree, and `bd`'s semantics become Monocle's — `--label` is
AND while `--label-any` is OR, so the UI has to say which it means.

**2. Activating a row fetches only the detail panel.** The list is not re-rendered.
Selection marking is a `data-class` expression per row comparing to one `$gissue`
signal.

*Why.* Guarantees the list cannot scroll or reload under the user, and costs one
`bd show` (0.06s) instead of an extra `bd list`. One attribute per row, zero signals
per row — Principle IV.2 bounds signals, not attributes, because only signals
serialize into every request.

*Rejected:* returning both fragments in one response (`html-fragment` already accepts
N elements). Simpler, but pays a list query per row click and risks scroll displacement.

**3. `thread`'s grid engine is ported, not depended on.** Its read-only half —
`render-grid`, `read-cell`, `col-header`, `sort-header`, `filter-form`, `pagination`,
`paginate`, `view-shell`, `query-string`, `signal-query-js`, `fetch-js` — carries no
Datomic dependency and ports directly. The editing half (`editor-cell`, the signal
naming scheme, the transaction pipeline) is dropped. Of `office-grid.js`'s three glue
items, keyboard nav and `pushState` mirroring port; the `beforeunload` dirty guard is
editing-only and does not.

*Cost.* A fork, not a shared library — a fix in one project does not reach the other.
Accepted because a shared library would have to abstract over two different data
layers, and the read-only subset is small enough to own.

**Also decided.** `docs/ui-conventions.md` gains §9 (master-detail), because Principle
VIII requires extending the playbook before implementing an interaction it does not
classify — §3 covers one morph target, not two that must stay in sync.

---

## 2026-08-13 — Feature 001: hierarchy reverses the query-delegation decision

**Decided.** The issue list renders as a tree — children indented under parents — and
sorting and paging apply to top-level issues only; a child never moves out from under
its parent. Consequently Monocle fetches the workspace's **full** issue set on every
list request and assembles, filters, sorts, and pages in-process.

**This supersedes the delegation decision** taken earlier the same day (feature 001's
first entry, and clarification Q1 in `specs/001-bd-issue-list/spec.md`), which had `bd`
doing the filtering and sorting via flags at ~0.07s per query.

**Why it had to change.** Measured against `../thread` (872 issues): `bd list --json`
is flat no matter what — `--tree` and `--pretty` affect only human-readable output, and
the JSON has no `children` key. `--parent` accepts a single id (`--parent "a,b"` returns
an empty array), so backfilling a page's children costs one invocation per parent,
~2.8s for a 40-root page. And a delegated filter returns a set whose parents are missing
whenever the parent doesn't itself match — but ancestors must be shown as context, or a
matching child loses its place in the tree.

**Cost.** Every list interaction now pays ~0.55s and 2.4 MB before parsing, against
0.07s before. That fits inside the 2s success criterion but consumes most of it, and it
promotes the busy indicator from a rare courtesy to a load-bearing part of the UI.

**Rejected:** dropping hierarchy to keep the fast path (hierarchy is the more useful
view for a tracker where 64% of issues have a parent); backfilling ancestors with
per-parent queries (slower than what it avoids). **Not reconsidered, but now the first
thing to revisit if the budget is exceeded:** a short-TTL cache, still barred by
Principle I.

**Structure measured, for whoever tunes this later.** 312 roots, 277 at depth 1, 283 at
depth 2; 115 distinct parents; largest sibling group 16; zero orphans and zero cycles
observed — though assembly still guards against both, because a hang inside a request
is a worse failure than a wrong row.

**Untested lever.** `bd list --format` accepts a Go template, which could emit only the
~8 fields the list needs and cut the payload by an order of magnitude. Three attempts
produced no rows at all (wrong field names, or broken in 1.0.3 — undetermined). Worth
another look before anyone considers caching.

## 2026-08-13 — The address carries the workspace, not only the cookie

**Decision.** The canonical query string stamped on every morph target (and mirrored
into the address bar) always includes `ws=<canonical path>` for the resolved
workspace. The session cookie remains the *default* for fresh loads and the nav
selector's POST still redirects to a bare `/`; but once a page renders, its workspace
is pinned in its URL and in the `$gws` signal seed. The workspace `<select>` form
carries `autocomplete="off"`.

**Why.** Found as a live bug: switch thread→monocle, press Back. Chrome restores the
thread page from the back/forward cache, *re-applies the changed select value*
(browsers restore form state on history navigation), and the cookie now names
monocle — three sources of truth disagreeing on one screen: thread rows, a dropdown
reading "monocle", and any subsequent fetch silently jumping workspaces via the
cookie. Pinning the workspace in the URL makes every history entry self-describing:
a restored or re-fetched entry renders its own workspace, and fetches issued from it
carry `ws=` explicitly, out-prioritizing the cookie.

**Cost.** URLs grow an ugly `ws=%2FUsers%2F…` parameter, and a shared link now names
the sender's filesystem path (harmless for a localhost single-user tool). The
alternative — cookie-only workspace with pristine URLs — was the original shape and
is what produced the bug; a `pageshow`-handler reload on bfcache restore was rejected
as heavier (defeats the cache for every Back) and still racy for in-page fetches.
