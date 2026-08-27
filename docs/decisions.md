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

## 2026-08-15 — A workspace the address names but cannot resolve is a state, not a fallback

**Decision.** `?ws` is resolved against the *selectable* list — the registry plus the
launch directory when it is unregistered (`workspace/selectable`), which is also
exactly the list the nav selector renders. A `?ws` naming anything else resolves to
nothing: both morph targets render an "Unknown workspace" state naming the path, and
`/issue/:id` answers 404. Resolution never falls through to the session cookie when
the address asked for something specific.

**Why.** The 2026-08-13 entry above pinned the workspace in the URL so every history
entry is self-describing. The fallback undid it for the one case that matters: remove
a workspace from `local/monocle.json` (or open an old link) and `find-workspace`
returned nil, so the request quietly used the *cookie's* workspace — the grid morphed
to workspace B's issues while the nav and the address still said A. That is the same
three-sources-disagree bug the pinning was written to kill, reachable by a different
route. The selector had the mirror-image defect: it offered the unregistered launch
directory but `select-workspace` rejected it, so an offered option did nothing.

**Cost.** A stale bookmark now shows an error instead of *something*, and the user has
to pick a workspace explicitly. Silently serving a different workspace's issues under
the requested name was the alternative, and it is worse: nothing on screen reveals the
substitution. Rejected too: 404ing the whole page (loses the nav, so there is no way
to choose another workspace) and auto-registering the named path (a URL parameter must
not write to the user-owned registry, FR-025).

## 2026-08-15 — bd's argv and bd's prose both stop at the client boundary

**Decision.** Every user-supplied id reaches bd only after a `--` terminator
(`bd show --long --json -- <id>`) and is shape-checked by `client/valid-id?` first; a
malformed id is a not-found, never a process. bd's own wording for an unknown id
(`no issue found matching "x"`) is matched in `beads/client`, which returns
`:kind :not-found`; render paths switch on the keyword.

**Why.** Ids arrive from the query string and from `/issue/:id`, and cobra parses
flags in any position, so `?issue=--db=/tmp/other.db` pointed bd at another database
and `?issue=-h` returned help text that failed JSON parsing. `--` fixes the class of
bug rather than the instance (verified against bd 1.0.3: `-h` after `--` is treated as
an id). Keeping the stderr regex in `views` also violated Principle I.3 — a reworded
bd message would have turned every missing issue into a red error box, and no test
covered it because the classification lived in a render path.

**Cost.** Two guards where one would nearly do, and `:kind :not-found` is now part of
the client's contract that callers must handle. An allowlist alone was rejected (it
must be widened whenever bd's id format grows, and a too-tight pattern silently 404s
real issues); `--` alone was rejected as a single point of failure for a
privilege-relevant boundary.

## 2026-08-15 — The registry file is canonicalized on read and written atomically

**Decision.** `read-registry` canonicalizes every stored `:path` the same way
`validate-submission` canonicalizes a submitted one (`~` expanded, symlinks resolved,
blank entries dropped); an unresolvable path is kept as written and reported
unreachable. `add-workspace!` runs under a process-wide lock and `write-registry!`
writes a sibling temp file that is then atomically renamed over the target.

**Why.** The file is documented as user-owned and hand-editable, but only the *write*
path canonicalized. A hand-written `~/projects/foo` was therefore permanently
"(unreachable)", never matched a `ws=` parameter, and did not collide in the duplicate
check — so adding the same directory through the dialog registered it twice, breaking
FR-017. Separately, the read-modify-write had no lock (a double-clicked dialog loses an
entry) and `spit` truncates in place: a crash mid-write leaves malformed JSON, which
`read-registry` reports and `add-workspace!` then refuses to overwrite — a registry
permanently stuck until repaired by hand.

**Cost.** Reading the registry now does filesystem work per entry (`toRealPath` per
workspace, per request) — measured in microseconds against a handful of entries, and
reachability was already being re-derived on every read by design. The lock serializes
a mutation that happens at human speed. Rejected: canonicalizing by rewriting the file
on read (reading must never mutate a file the user owns, and it would fight their
formatting).

## 2026-08-15 — The panel reads comments from the show payload, not a second bd call

**Decision.** `bd show --long --json` inlines the issue's full `comments` array, so
`issue/parse-show` parses it and `issue-panel` renders from that. Opening a panel costs
ONE bd fork. `client/comments` stays, unused by the app, as the oracle an
`^:integration` test compares the inlined array against.

**Why.** Every row click forked bd twice — `show` then `comments` — and the second call
returned exactly what the first already contained. Measured against bd 1.0.3 with 32
comments on one issue: `show` returned all 32, byte-identical to `bd comments`. That
also resolves research.md O1, which had the populated comment shape marked unverified.
On the full page the two morph targets' bd calls now overlap (the panel renders in a
future while the grid runs), so a deep link is one round trip deep instead of three.

**Cost.** The panel's comment list is now only as complete as bd's inlining. If a
future bd truncates or drops `comments` from `show`, the panel would quietly show fewer
comments — which is why `client/comments` was kept and the integration test asserts the
two agree: that test fails loudly instead. Rejected: skipping the second call only when
a `comment_count` field says zero — bd 1.0.3 does not emit `comment_count` at all, and
an absent `comments` key already means none.

## 2026-08-15 — A second `bin/monocle` hands its directory to the running server via ?ws

**Decision.** When `bin/monocle` finds a server already healthy, it opens
`/?ws=<percent-encoded canonical launch dir>` instead of a bare `/` — but only when
that directory is itself a Beads workspace. `LAUNCH_DIR` is now `pwd -P`, the physical
path, because the server identifies a workspace by its canonical path.

**Why.** FR-018 forbids starting a second server and FR-019 wants the invocation
directory to be the workspace; the already-running branch honored the first and
silently dropped the second, so `cd ~/projects/other && bin/monocle` opened whatever
project the *first* invocation had started in. `?ws` is exactly the pin the 2026-08-13
entry introduced, so the launcher can now express "this directory" to a process it did
not start.

**Cost.** If the directory is not registered with the running server, the page shows
the "Unknown workspace" state naming the path (with the add hint) rather than issues —
honest, and one click from fixed. Rejected: having the launcher POST to
`/workspace/add`, which would let a shell command write to the user-owned registry
(FR-025 keeps that a deliberate UI action); and restarting the server against the new
directory, which FR-018 forbids and would discard the other project's session.

## 2026-08-15 — Writes go over SSE; `web/datastar.clj` gains its first SSE helper

**Decision.** Every write in feature 002 (field commit, close, create, label) responds
over Server-Sent Events using the Datastar SDK's http-kit adapter, and
`mlimotte.monocle.web.datastar` gains an `sse-response` helper beside `html-fragment`.
Reads — opening an editor, cancelling one, the grid and panel fragments — stay plain
`GET` returning `text/html`. The SDK and its adapter were already declared in
`deps.edn` and until now unused.

**Why.** A commit must patch an element **and** clear that editor's pending/baseline
signals in the same response. If it patched only the element, the next fragment render
would re-apply the stale pending value and the user's committed edit would appear to
revert; if it cleared signals in a second round-trip, the two could interleave with a
concurrent change. ui-conventions §4 already reserves SSE for exactly the
elements-and-signals case — this is the first interaction Monocle has that needs it.
The close write makes the same point structurally: it patches `#issue-panel`,
`#issue-grid`, and `#notice` together, and doing that as three GETs would show three
separate flickers.

**Cost.** A second response shape to keep straight, and SSE's lifecycle (the connection
must be closed by the handler) is a failure mode plain Ring responses do not have. The
helper exists so that lifecycle lives in one namespace rather than in each write
handler. Streaming is deliberately **not** adopted for reads — a fragment that is one
response has no reason to be a stream, and mixing the two transports on the read path
would make "which one is this" a question at every endpoint. Rejected: doing writes as
GET+html and clearing signals from a `data-on:*` expression after the response — it
puts the correctness of the commit in the client's hands and races the morph.

## 2026-08-15 — `data-signals__ifmissing` satisfies Principle V.5; plain `data-signals` stays prohibited

**Decision.** The field-editor fragment seeds its pending (`ed_*`), baseline (`or_*`),
and dirty (`pd_*`) signals with **`data-signals__ifmissing`**, and this is read as
compliant with constitution Principle V.5 ("a fragment MUST NOT emit `data-signals` for
pending/baseline signals"). Plain `data-signals` for those signals remains prohibited,
and the reading is written into `docs/ui-conventions.md` §10 rather than left to be
re-derived.

**Why.** V.5's stated rationale is that re-emitting **resets the user's edits**. The
`__ifmissing` modifier writes a signal only when it is absent, so it cannot reset
anything — the intent is satisfied while the literal wording is ambiguous about whether
the modified attribute counts as "emitting `data-signals`". It is also what makes a
re-opened editor keep an in-progress edit, which is a requirement of the pattern rather
than a nicety. This is `thread`'s scheme, where the same seeding has been in service.

**Cost.** A rule that now depends on a modifier, so a future reader skimming for
`data-signals` in the editor renderer will find something that looks like a violation
and has to be told why it is not — which is the reason this entry and the §10 text
exist. If a reviewer rejects the reading, the fallback is to seed both signals from the
editor control's own value instead of an attribute: more generated expression, no
behaviour change, and it becomes a Complexity Tracking row in the plan. Rejected:
amending Principle V.5's wording, which would edit a binding constitution clause to
suit one feature.

## 2026-08-15 — JS glue gains its third item: a `beforeunload` dirty guard

**Decision.** `resources/public/js/monocle.js` grows from two enumerated items to
three. The new item is a `beforeunload` listener that calls `preventDefault` when the
page holds unsaved editor text. It reads that fact from a single server-named signal,
`$dcount`, mirrored onto a DOM attribute by a generated expression — the glue neither
knows a signal name nor counts anything itself. **In-page** navigation (row activation,
panel dismiss, workspace switch, close) is *not* guarded here: those stay declarative,
as `$dcount > 0 ? confirm(…) && <action> : <action>` in the server-generated expression
that already performs the action.

**Why.** 001's glue header states that a third item "is a design decision requiring a
docs/decisions.md entry, not an edit here" — this is that entry. ui-conventions §6
already names a `beforeunload` dirty guard as a legitimate glue item, and the reason is
concrete: browsers honour the unload prompt only from a real listener calling
`preventDefault`, which no Datastar attribute expresses. Spec FR-008 requires the warning
for page unload as well as in-page navigation, so the two halves are split by what each
mechanism can actually do rather than by preference.

**Cost.** The glue budget is now three items, and `dcount` becomes a page-level signal
every editor has to maintain on open, commit, and cancel — a counter that can drift out
of step with reality if an editor path forgets to adjust it, which would either nag on a
clean page or fail to warn on a dirty one. It is one signal of fixed size, so Principle
IV.2's bound on signal count is untouched. Rejected: guarding in-page navigation from
the glue too, which would mean intercepting clicks the server already owns and
reconstructing what each one does; and skipping the unload guard entirely, which would
leave FR-008 half-implemented in the case where the work is hardest to recover.

## 2026-08-15 — The SC-007 audit: five more bd fields, all read-only, two of them new

**Decision.** `bd update --help` and `bd create --help` were walked against the field
classification (002 data-model.md §1) on bd 1.0.3. Five fields bd accepts values for and
reports in `bd show --long --json` are recorded as **read-only and not surfaced**:
`spec_id`, `external_ref`, `metadata`, `ephemeral`, and `no_history`. The register lives
in `editors/read-only-fields`, next to the fields that ARE shown read-only, with a
reason on each.

**Why.** SC-007 requires that every field the tracker accepts a value for is either
editable or explicitly read-only — a field in neither is the silent gap the criterion
exists to prevent. The first three were anticipated by Out of Scope's catch-all ("any
tracker field the Requirements section does not name") and the audit confirmed they
behave as assumed. **`ephemeral` and `no_history` were not anticipated by the spec at
all**: they are per-issue flags (`--ephemeral`/`--persistent`, `--no-history`/`--history`)
that govern an issue's lifetime and whether its changes enter Dolt history. They are
tracker plumbing rather than issue content, so they are recorded rather than given
editors.

Also confirmed and deliberately NOT new rows: `--append-notes` and `--set-labels` are
alternate write MODES for `notes` and `labels`, not additional fields; `--claim` sets
`assignee`; `--body-file`/`--design-file`/`--stdin` are alternate input channels for
fields already covered (002 research D7 rejects stdin).

**Cost.** The register now mixes two things — fields shown read-only in the panel, and
fields not shown at all — and the distinction lives only in each entry's wording. The
alternative was a second table, which would be one more place for the next audit to
forget to check. Rejected: giving `ephemeral` and `no_history` editors, which would put
two operational switches in a triage UI and invite someone to flip one without knowing
what it does to their history.

## 2026-08-15 — SC-002 measured at 1000 issues; the suggestion read is the slow part

**Measured**, on a throwaway workspace of exactly 1000 issues (bd 1.0.3, warm):

| Interaction | Time |
|---|---|
| One field commit, end to end (POST → baseline re-read → `bd update` → FR-003 re-read → patched fragment) | **0.33–0.38 s** |
| Opening a plain field editor (one `bd show --long`) | ~0.34 s |
| Opening the **assignee** editor (adds the FR-016b suggestion read over the full issue set) | **1.19–1.24 s** |

**Decision.** SC-002's 2 s budget is met with a wide margin: a commit costs about a
sixth of it, and that is with BOTH mandatory reads in the path — the FR-002a baseline
comparison and the FR-003 re-read. No change is warranted, and none is made.

**The finding worth writing down is the other row.** The open-set suggestion read costs
about **0.85 s on top** of an ordinary editor open at 1000 issues — it roughly
quadruples the latency of opening the assignee or add-label editor. FR-016d deliberately
refuses an issue-count threshold and names measurement as the thing that would justify a
time budget or the FR-016f recency window; this is that measurement. **No window is
applied here**, because FR-016f requires a stated span and a deliberate choice, and
0.85 s on an explicit user action is tolerable rather than broken. It is recorded so the
next person to feel it has the number rather than a guess, and knows which lever
FR-016f already licenses.

**Cost.** The suggestion read stays at full cost until someone decides otherwise. The
alternative — quietly adding a 90-day window now — would be exactly the unannounced
narrowing FR-016f forbids, and would make the assignee list silently different from the
one the filter controls offer.

## 2026-08-16 — FR-030 amended: a reopened issue shows no close reason, because bd discards it

**Decision.** FR-030 required the close reason from a previous closing to stay visible
until the issue was closed again. It is not satisfiable and the requirement is amended
(spec FR-030a) rather than worked around: `bd update --status <non-closed>` on a closed
issue **clears `close_reason` and `closed_at` both**, measured against bd 1.0.3. A
reopened issue therefore shows no close reason, because there is none.

**Why.** The only way to keep showing it would be to remember the last value Monocle
saw — a cache of issue data, which Principle I.2 forbids precisely because it goes stale
the moment anyone edits outside Monocle, and the constitution's own premise is that the
tracker IS edited outside Monocle between every pair of requests. A remembered close
reason would be worse than an absent one: it would look like tracker data while being
this process's memory, and it would survive a second writer reopening and re-closing the
issue with a different reason. Showing nothing is the honest rendering of what the
tracker holds.

**Cost.** History is lost on reopen, and Monocle cannot help — the reason a piece of
work stopped is gone the moment someone restarts it. That is a real loss, and it belongs
to bd rather than to this feature; `monocle-4r7` (a view of an issue's change history)
is where it would be recovered if bd ever exposes one. An `^:integration` assertion in
`beads/client-test` pins bd's current behaviour, so a future bd that PRESERVES the
reason fails there loudly and FR-030 can be reinstated instead of quietly staying
amended. Rejected: caching the last-seen reason (Principle I.2); and warning the user
before a reopen that the reason will be lost, which puts a modal in front of the
ordinary status editor for a fact bd is responsible for.

## 2026-08-16 — Collapse state rides the address as one signal, not the state store

**Decision.** Expand/collapse of a parent's subtree is a `collapsed=<id,id,…>` view
param carried by ONE signal (`$gcollapsed`), threaded through `extra-filters` like every
other non-filter view param. A toggle sets the signal to the list the SERVER computed
for that click and refetches `#issue-grid`; the server drops the descendants of a
collapsed id in `tree/flatten-tree`, so the rows are absent from the document rather
than hidden by CSS.

**Why.** `ui-conventions.md §2` homes expand/collapse in `:ui/state-store`, keyed by a
per-tab envelope. That would have cost a `tabid` signal, a store key, a new route, and —
the real problem — an extra `bd list` fork per click while producing a view that no
reload or shared link could restore. The param already had a home: the grid engine
threads arbitrary view params, the URL-sync glue already mirrors them, and back/forward
already reparses them. Hiding the rows client-side instead was rejected outright: the
keyboard glue walks `tbody tr.grid-row`, so CSS-hidden rows stay in the walk and Down
lands the focus ring on nothing.

**Cost.** The param grows with USER ACTIONS (one short id per fold), not with the data —
§2's rule is about state that scales with the row count, which this does not. It is still
unbounded in principle: fold 100 parents and the query string carries ~1.2 kB. No cap is
imposed, because a cap that silently unfolds something is worse than a long URL. A
collapsed id whose issue later leaves the view (filtered away, closed) stays in the param
harmlessly and reappears folded if the issue comes back. `§2` is amended by this entry
for this one case; a genuinely per-tab, non-shareable piece of view state still belongs
in the store.

## 2026-08-16 — Status is a checkbox row, and "nothing ticked" needs its own spelling

**Decision.** The status filter is a row of checkboxes over the workspace's own status
vocabulary (`bd statuses`, cached; `builtin-statuses` when unreadable), not a `<select>`.
The `status` param keeps its existing spellings — blank for bd's default set (everything
but closed), `all` for everything, a comma list otherwise — and gains `__none__` for an
empty selection. Each box carries the server-computed param value ITS OWN toggle
produces, so nothing about set arithmetic happens in the browser.

**Why.** Status is the only filter that is genuinely a SET: bd's `--status` takes a list,
and its default is a set no single option can name — the old chooser had to spell it
"Status: not closed" and could not express "open + blocked". A blank param cannot double
as "nothing ticked" because blank already means the default set, which is its opposite;
`__none__` matches no status, so `query/status-pred` yields an empty list with no special
case anywhere.

**Cost.** Six-ish boxes take a line the chooser did not, which is why the row is styled
at chrome density and sits below the choosers. Each box carries a full fetch expression
(~600 bytes of attribute), so the toolbar's HTML grew — the alternative was computing the
next set client-side, which `§1` forbids. A workspace with many custom statuses gets a
row that wraps.

## 2026-08-16 — The panel width is a signal + a CSS custom property, not a glue item

**Decision.** The drag bar between `#issue-grid` and `#issue-panel` is entirely
declarative: `data-on:pointerdown/move/up` with pointer capture on the bar itself, two
signals (`$panelw`, `$pdrag`), and `data-style` writing `--mc-panel-w` onto
`.issue-split`. Arrow keys move it too. The chosen width is mirrored to `localStorage`.

**Why.** Pointer capture retargets move/up onto the bar, so no `__window` listener and no
glue item — the JS glue budget stays at three. The width is a device fact the server
cannot know (`§2`), and a data-driven width is the inline style `§7` explicitly licenses.
Datastar 1.0.2 ships no `data-persist` (verified against the pinned bundle), so
`localStorage` is read in `data-init` and written on drag end.

**Cost.** `$panelw`/`$pdrag` serialize into every request's query string, as all signals
do — two small fixed entries, within `§2`'s envelope. The preference is per-device and
invisible to the server, so it cannot follow a user to another machine, and a private
window starts at the default. `:has()` hides the bar when the panel is dismissed, which
pins the minimum browser at Chrome 105 / Safari 15.4 / Firefox 121 — already required by
nothing else here, so it is a new floor.

## 2026-08-16 — The nav's "as-of" ages client-side, from a stamp the server moves

**Decision.** The nav shows how stale the visible issues are ("just now", "3m ago"). The
server seeds `$asof` on `<body>` at render and `grid/fetch-js` re-stamps it on every grid
fetch; `data-on-interval__duration.30s` ticks `$now`, and a `data-text` expression turns
the pair into the phrase. The absolute read time rides on the element's `title`.

**Why.** Without a tick the phrase freezes at "just now" and lies about a tab left open,
which is the whole point of showing it. "Now" is the one value the server cannot supply —
`§2` already classes the clock with viewport and scroll as a device fact. The stamp is
taken when a fetch is ISSUED rather than when it lands: the phrase is coarse to the
minute, and threading a landed-at time back through a plain HTML fragment would mean
either an SSE response for every read or a second morph target in the grid fragment.

**Cost.** `$asof`/`$now` are two more signals on every request. A read that takes seconds
is reported seconds early. The phrase is derived in a rung-(d) expression, which is the
edge of what `§1` allows — it formats elapsed time and touches no issue value; a
longer expression than that belongs on the server. The nav on `/issue/:id` shows page
render time and only ages, because that page has no grid to refetch.

## 2026-08-16 — Significant labels are configuration, and their pill color is an inline style

**Decision.** A handful of labels carry workflow meaning; the rest are created ad hoc.
Which handful is **per-user**, so a `pinnedLabels` array in the user's own config file
(`local/monocle.json`) declares them, each with an optional `color`. It is read on every
request off the same parse as the workspace list, so an edit needs no restart; the write
path is fixed to preserve it (see the next entry). `web/labels/normalize` is the one
gate between that raw value and any renderer.
`web/labels` is everything the UI does with that list: pinned labels lead the
panel's quick-add chooser and the list's label filter — each in an `<optgroup>` — sort
first in every pill row, and render as their own pill. A configured color is written
onto the element as `--mc-pill-bg` / `--mc-pill-fg`, and the INK is computed server-side
from the background's WCAG luminance rather than configured.

**Why.** Nothing in the tracker distinguishes `polish` from `spec-002`; only the person
using it can. Deriving significance from the data (frequency, recency) would guess, and
guess differently per workspace. The color has to be an inline style because it is data
— the `§7` exception — and overriding the two custom properties the pill already READS
means the class rule (`.label-pill.pinned`) and the inline pair compose by the ordinary
cascade, with no `!important` and no second set of properties. Ink is computed because a
config file cannot know it picked an unreadable pair, and an unreadable pill is a bug
rather than a preference.

**Cost.** `:color` is **hex only** (`#rgb`/`#rgba`/`#rrggbb`/`#rrggbbaa`): the value
reaches a `style` attribute, so a form that can carry `;` or `(` is CSS injection, and
named colors cannot be read for luminance. A typo silently costs the pill its color (the
label still pins) — config.clj is loaded before logging is configured, so there is
nowhere to warn. The quick-add chooser's non-pinned half still comes from the FR-016b
suggestion read, so it is empty until that GET lands and after a failed add; the pinned
half, being config, is always there. Pinned labels are offered in the filter whether or
not anything carries them, so a filter can now return zero rows by design.

## 2026-08-16 — `local/monocle.json` is the user's config file, and Monocle rewrites one key of it

**Decision.** `local/monocle.json` is not "the workspace registry" — it is the config
file, holding the registry plus settings Monocle only ever reads (`pinnedLabels` today).
`workspace/read-registry` becomes `read-config` and returns the whole parsed document;
`add-workspace!` rewrites the `workspaces` key **in place** and writes every other key
back untouched, using the document parsed under the same lock. `config/WORKSPACES_FILE`
becomes `CONFIG_FILE` and now holds only the PATH — the file's contents are read per
request, not at startup.

**Why.** Settings were first put in `local/env.edn`, the layered env mechanism
(`file → env var → system property`) that already served ports and timeouts. That was
wrong for a setting a person edits: the file is undiscoverable (a user looking for "the
monocle config file" finds `local/monocle.json`, which is named for the product), and a
value read into a `def` at namespace load needs a restart, while the workspace list in
the very same directory is live. Both problems disappear when the setting lives beside
the workspaces and is read the same way.

The write path had to be fixed first: `write-registry!` rebuilt the file as
`{:version 1 :workspaces …}`, dropping every other top-level key. Storing a setting there
without that fix means "+ Add workspace" silently erases it, and the loss presents as
*the setting never worked* — the hardest kind of bug to report.

**Cost.** Every request now parses `pinnedLabels` whether or not anything renders a pill;
it rides on a parse that already happened, so the cost is the keyword lookup, but the
file is now on the hot path for a second reason. `read-config` returns a `:document` key
that exists solely for the write path — a parsed-JSON map leaking one function further
than it otherwise would. Two spellings (`pinnedLabels`, `pinned-labels`) are accepted,
because a config that silently does nothing over a hyphen is the exact failure this
setting must not have. And the env-layer route to this setting is gone: it can no longer
be overridden by an env var for a one-off run.

## 2026-08-16 — Dark mode is a config setting, one HTML attribute, and `light-dark()`

**Decision.** `theme` in `local/monocle.json` takes `"light"`, `"dark"` or `"system"`
(`"auto"` accepted as a synonym), defaulting to `"light"`. `web/theme` is the single gate:
it normalizes the raw value and returns the `<html>` attributes to merge —
`data-theme="dark"`, `data-theme="light"`, or **nothing at all** for `"system"`. Every
color token in `tokens.css` becomes `light-dark(<light>, <dark>)`, resolved against a
`color-scheme` the file declares itself (`light dark` on `:root`, pinned by
`:root[data-theme="light"|"dark"]`). Nothing else in the codebase branches on the theme.

**Why.** The one attribute does two jobs: it selects the dark half of every token and it
flips Pico, whose own rules key off the same `data-theme`. Any other mechanism (a class, a
signal, a stylesheet swap) leaves Pico light while the app goes dark and turns the whole
feature into a fight with the base layer. It cost nothing because §7 of ui-conventions was
already enforced — `app.css` holds no color literal, so re-pointing the tokens re-skins
the entire app. Verified in a browser across all three states, including forced light on a
dark OS; every text element on the list and panel clears 4.5:1.

`light-dark()` rather than a duplicated dark block: a second block of ~25 declarations
drifts, and the failure is silent — a token added to `:root` alone simply keeps its light
value forever, and nobody notices until they open the app at night. Both halves on one
line make a half-written token visible in the diff that adds it.

**Cost.** `light-dark()` takes colors only, so `--mc-shadow` had to be split into
`--mc-shadow-color` plus a shape, and `--mc-select-caret` — an SVG data URI with the
stroke baked in — cannot use it at all: it is duplicated into two selectors
(`[data-theme="dark"]` and `prefers-color-scheme` + `:root:not([data-theme])`), the only
place in the file where the palette exists twice. `light-dark()` also pins the app to
browsers from 2024 on, which a local-only tool can afford and a shipped one might not.

`"system"` being spelled by the ABSENCE of the attribute is a trap worth stating: the
obvious `data-theme="system"` silently pins the page to light, because Pico's auto rule
is `:root:not([data-theme])`. And `page-shell` grew an opts map as its first argument —
two call sites and three tests — where before it took only a title.

The default stays `"light"` rather than `"system"`, so an unconfigured user sees exactly
what they saw before; the price is that dark mode is opt-in even for someone whose OS has
been dark for years. `--mc-pill-ink-light` / `--mc-pill-ink-dark` are deliberately NOT
theme-switched: they name a contrast against a configured pill color, which is the same
color in both themes.

## 2026-08-16 — An id in the search box jumps; one match opens itself

**Decision.** Two rules, one mechanism apart but the same intent — the view stops
filtering once it can answer.

`views/view-params` trims every param at the edge. When the trimmed `q` equals an issue
id in the workspace (exact, case-insensitive), `query/id-jump-pred` replaces the whole
filter predicate: **every other filter is disregarded**, and the active-filter line is
replaced by one that says so. Separately, whenever the filtered tree holds exactly one
match (`query/sole-match`), the grid fragment carries an invisible `data-init` element
that sets `$gissue` and fetches `/panel` — and then removes itself.

**Why.** The filters exist to find a record you cannot name. Naming one outright is a
different request, and the case that forces the distinction is the ordinary one: the
default status filter hides closed issues, and pasting an id is exactly what someone
does when chasing a closed one. Exact match rather than prefix — a prefix would make
`bd` mean "jump to any id containing bd", which is what `:q` already does honestly.

The one-shot removes itself because `data-init` runs on insertion and on an expression
*change*, and opening the panel does not re-render the list. Without `el.remove()` the
element sits in the DOM after firing; dismiss the panel, re-run the identical search,
and the morph delivers a byte-identical element that runs nothing. That was observed in
a browser, not predicted — the first implementation reasoned that the element's presence
would flip with the state, and it does not. The removal goes AFTER the `@get`: a fetch
issued from a detached element has nobody left to own it (also checked, and it works in
this order).

**Cost.** `query/count-matches` is now `(count (matches …))`, so counting builds a vector
instead of folding an integer — one traversal shared by the count and the single-match
rule, at the price of holding every matching node. The jump reads its candidates from the
list `bd` already returned, so it costs no extra process, but it means an id that exists
in the tracker and is filtered out of *this workspace's* list simply does not jump.
`views/toolbar` grew from five positional arguments to an opts map (two test call sites).
And the auto-open costs one extra `/panel` fetch on a full page load that lands with a
single match, because the page renders both targets before the grid knows the count.

Rejected: making `/grid` an SSE response so it could patch the panel too (§4 says reads
are GET+html, and every sort link and page link would inherit the machinery); a render
nonce in the expression to force re-evaluation (works, but puts a meaningless value in
the markup and fires on every render rather than once); and refetching the panel from
every filter action (a second `bd` fork per keystroke-free filter change, to answer a
question the grid had already answered).

## 2026-08-16 — `hiddenFields` subtracts detail rows, and stops at presentation

**Decision.** A fourth setting in `local/monocle.json`. `hiddenFields` is a list of row
names; `issue-panel/normalize-hidden` turns it into a set of row keys, and every row
renderer in the panel takes that set. The vocabulary is the `hideable` table — every row
the page renders, mapped to the extra spellings it answers to — and a name outside it is
skipped, like an unusable pinned label.

**Why.** Which fields are noise is per-person (the request was "I never use Estimate"),
so it is configuration, and it goes in the file the user already edits. The synonyms are
load-bearing: someone hiding a row types what they see on screen (`"Estimate"`,
`"Close reason"`, `"Acceptance criteria"`), and a setting that only works if you guess
the internal key reads as broken. One name covers every place that name appears — hiding
`dependents` takes both the count row and the list section, because leaving `Dependents 1`
above nothing is worse than either alternative.

Hiding is presentation and stops there: the field's editor route and write path are
untouched. A config file that decided what may be *written* would be a permission system
wearing a preference's clothes, and its first symptom would be a write refused with no
visible reason.

**Cost.** `hideable` is a second register of the panel's fields beside `editors/fields`
and `editors/read-only-fields`, and nothing forces the three to agree — a row added to
the panel and not to `hideable` is simply not hideable, silently. The row helpers
(`meta-row`, `date-row`, `editable-row`, `editable-longform`) all grew a first argument
carrying the set, which is why they take it rather than each call site wrapping itself in
a `when`: the wrapping version is the one where the tenth row gets forgotten.

## 2026-08-16 — Copying an id: Alt+click, and a message #notice must not hold

**Decision.** Alt (Option) + click on a list row copies that row's id to the clipboard
and opens nothing; the detail panel carries an ordinary `<button>` doing the same. The
confirmation goes to `#copied`, a shell element of its own, and clears on a 1.6s timer.

**Why.** `#notice` holds the outcome of a tracker write until the next round-trip
replaces or clears it, and deliberately never expires (ui-conventions §10). A copy writes
nothing, so no round-trip is coming — a timer is the only thing that can clear it, and
putting it in `#notice` would mean either a stale line sitting there or `#notice` growing
a timer for everything. Separate element, separate rule.

Alt is the modifier a browser gives no meaning to on a click; Ctrl/Cmd/Shift already fall
through to the row's real link and must keep doing so. Alt+click alone would leave the
action pointer-only, which §10 forbids, so the keyboard path is the panel's button —
there is one record there and room for a control, the same argument that made the panel's
pencil permanently visible while the list's is revealed.

**Cost.** The list's copy affordance is undiscoverable: nothing on a row says Alt does
anything (its hint lives on the panel's button instead). The clipboard write needs a
secure context, which localhost satisfies but a future non-local deployment would not,
and its rejection path is handled rather than reported anywhere but the same line. And
`#copied` is a second shell-level message region, so a page can now show two at once.

## 2026-08-16 — Dependencies and Dependents are a table, not a list

**Decision.** `issue-panel/relation-list` renders a `<table class="relation-table">` —
no header row, no borders except a hairline between rows, four columns (relationship,
id, status, title) and the relationship column dropped entirely when no relative has one.
Parent uses the same table.

**Why.** These lists are scanned for an id, not read. The `<ul>` gave every relative a
bullet, an indent, and a line of prose (`blocks thread-2cfj — Unit Alias tab… (closed)`),
which made ten dependencies a page of text; the columns line up and the row is one line
whenever the title fits.

**Cost.** Most of the CSS is undoing Pico's generous `<table>` styling, so a Pico upgrade
can move it. A long title still wraps, so a row is not *always* one line — the
alternative was truncating with an ellipsis, which hides the only part a reader might be
scanning for. And `--mc-relation-line` is a second, dimmer hairline token beside
`--mc-line`, because a full-strength rule inside a block that already has a heading reads
as a second panel.

## 2026-08-16 — The favicon is a fixed-palette tile, outside the theme

**Decision.** `resources/public/img/favicon.svg` is the Monocle mark — a lens with a
three-bead cord — knocked out in white on a navy `#33559e` tile, with an amber `#f2c14e`
bead at the center. Its colors are literals, not tokens, and it does not respond to
`prefers-color-scheme` or to the `theme` setting. A 32×32 PNG sits beside it as
`favicon-32.png` and is declared FIRST in the shell's head, so a browser that cannot use
an SVG icon keeps the raster; both go through `assets/asset-href` for the version query.

**Why.** A favicon renders in browser chrome, not in the page, so the config's `theme`
(web/theme) is the wrong signal — the user can run the app light on a dark OS, or the
reverse. Five theme-aware line-mark candidates were drawn and compared at true 16 px on
both grounds; each needed a `prefers-color-scheme` block *inside* the SVG to stay legible
on either tab strip, which is a second, OS-driven theme mechanism that nothing else in
the app has. The tile carries its own background instead, so one drawing reads on any
chrome and the mechanism disappears.

**Cost.** The mark is the heaviest thing on a tab strip — a solid block of navy next to
other sites' line art — and it cannot pick up a future palette change automatically, since
its colors are copies of `--mc-link-fg` and the pinned-label amber rather than references
to them. The raster must be regenerated by hand whenever the SVG changes; the generator
lives outside the repo. The rejected candidates (a monochrome cord mark, a magnified bead,
a bead strung through the lens, three beads under glass, the lens threaded as a bead) are
not kept anywhere in-tree.

## 2026-08-16 — The label add is one control, not a chooser plus a field

**Decision.** The panel's add-label editor is a single `<datalist>`-backed text field.
The grouped `<select>` that sat beside it (`editors/label-quick-add`, the "pick…"
chooser) is gone, with its `.label-quick` rule and `--mc-label-quick-w` token.
`labels/chooser-options` stays — the list's label *filter* still groups its options.

**Why.** Reported as a bug: "+ label" expanded to two drop-downs. It was two, and Chrome
draws the datalist field with the same arrow, so nothing on screen said which was which.
The field is a strict superset — it suggests every label the chooser offered, in the same
pinned-first order, and additionally takes a label that does not exist yet, which is the
only way to introduce one. Keeping the chooser and cutting the field was the other option
and would have removed that capability.

**Cost.** A `<datalist>` has no `<optgroup>`, so the pinned labels lead the list instead
of sitting under a "Pinned" heading — the config's significance is now conveyed by
position alone in this one place (ui-conventions §12 keeps the grouped rule for the
filter). The datalist also degrades differently per browser: it is a browser affordance
rather than markup we control, and it cannot be styled.

## 2026-08-16 — The detail panel's identity is a sticky strip

**Decision.** The panel's id, copy button, full-page link, dismiss ✕, title and label row
are wrapped in one `.panel-sticky` div pinned at `top: 0` inside the panel's own scroll
container. The panel's `padding-top` moves onto the strip (`:has(.panel-sticky)`), and
the standalone full page now sets `overflow: visible` on the panel so the window owns
that scroll. New token `--mc-sticky-z: 1`, and `--mc-panel-bg` for the strip's ground.

**Why.** The panel scrolls a long description past its own header, leaving prose with no
id, no title, and no visible way out — beside a list that is scrolling separately. One
wrapper rather than several stacked stickies with computed offsets: the title wraps to a
variable number of lines, so any hand-computed second offset is wrong most of the time.

**Cost.** A long title is charged twice — it takes its lines out of the scrolling body
for the whole session, and on a narrow panel that is a real bite. Uncapped deliberately:
clamping the title would have to fight the click-to-edit field it contains. The
`padding-top: 0` and the standalone `overflow: visible` are both load-bearing, not
tidying — see ui-conventions §9 for the two mechanics (sticky pins the MARGIN box; an
overflow ancestor is the scrollport even when it never scrolls).

## 2026-08-16 — The top nav pins, and its height becomes a token

**Decision.** `.top-nav` is `position: sticky; top: 0` at `--mc-nav-z: 10`. Its height is
declared, not discovered: `--mc-nav-h: 2.5rem` is both the bar's `min-height` and the
number the panel measures from (`top: calc(var(--mc-nav-h) + var(--mc-gap-sm))`,
`--mc-panel-max-h: calc(100vh - var(--mc-nav-h) - 2rem)`), and the standalone page's
identity strip sits at `top: var(--mc-nav-h)`. `main` gives up its top padding.

**Why.** Which workspace you are in, and the way to make an issue, are not things to
scroll back for — the same argument as the panel's identity strip, one level out. CSS
cannot read an element's height into another element's `top`, so something has to own the
number; making the bar obey the token rather than the token chase the bar is what stops
the two drifting apart in a way that presents as the panel sliding under the nav.

**Cost.** A third place now depends on `--mc-nav-h`, and a future control taller than
2.5rem breaks all three at once — the bar will clip its own content first, which is at
least a visible failure rather than a silent overlap. 2.5rem was chosen by measuring the
natural height (2.433rem at rem=21) and re-checking it at each root font size Pico uses
(peak 2.477rem at 16px); the slack is ~1.4px of dead space in the bar. `main`'s lost top
padding moves the whole page up half a rem — the pinned bar now sits flush against the
window edge, which is a real change to the resting look and was accepted as what a pinned
bar looks like. The alternative considered and rejected was an app-frame layout (shell as
a full-height flex column, `main` as the scroll container): it removes the offset
arithmetic entirely, but changes the page's scroll model, browser scroll restoration, and
the `scrollIntoView` in the roving-focus glue — too much for pinning a bar.

## 2026-08-17 — Comments become a section with a write path, and the count row goes

**Decision.** The panel's bare `<ul>` of comments becomes `issue-panel/comment-block`:
the `#comments-<hex(id)>` morph target, a dense hairline log oldest-first, a keyword pill
for an all-caps `PREFIX:`, and an add box behind a `＋ comment` button posting to a new
`POST /issue/comment` (`client/add-comment!` → `bd comments add --json -- <id> <text>`).
`issue/parse-comments` now sorts by `[created-at id]`. The `<dl>`'s `Comments <n>` row is
removed; the section heading carries the count. New: `editors/comment-*` names, §14 of
ui-conventions.md.

**Why.** Comments are where a human hands an agent an instruction it can tell apart from
text an agent wrote — the attribution is the feature — and until now they were readable
only as an afterthought at the bottom of the page and writable only from a terminal. The
prefix pill exists because the *user's* convention (`QUESTION:` = answer before writing
code, `GUIDANCE:` = a constraint) is invisible in a wall of monospace, and the whole point
of the convention is being able to spot which is which at a glance.

The count row went because `bd show --long` does not report `comment_count` at all
(measured: three comments in, the key absent), so the row was a number that was usually
missing and, when present, could disagree with the list directly beneath it.

The block lives in `web/issue-panel`, not `web/editors` beside `label-block`. Comments are
a section of the RECORD whose list is the bulk of it and whose box is the only editor
part, and the timestamps are formatted in the panel. `web/editors` still owns every signal
name, the route and the element ids — the naming rule (ui-conventions §2) is unchanged.

**Cost.** A second namespace now renders a morph target that `web/writes` patches, so
`writes` requires `issue-panel` directly. The `[created-at id]` tiebreak is a bet that bd
keeps issuing UUIDv7 comment ids; if it ever switches to a random v4, comments written
inside the same second will order arbitrarily and nothing will fail loudly — the
`comments-in-the-same-second-are-ordered-by-their-uuidv7-id` test pins the assumption but
tests the parser, not bd. Rejected: sorting in the renderer (two source shapes, so two
places to forget) and putting the block in `web/editors` (would have dragged `java-time`
into a namespace that deliberately has no dependencies beyond rendering).

The keyword parse is heuristic and always will be. `NOT DONE: …` gets no pill (one word
only) and `HTTP: the header` gets one. Both were accepted over a closed keyword list,
which would silently ignore the third word the user invents — indistinguishable from a
bug, in a store where the comment cannot be edited to work around it.

## 2026-08-17 — `bd ready` becomes a filter, computed in-process

**Decision.** A `ready` checkbox leads the status row, backed by `query/ready-pred`:
open, not ephemeral, and no `blocks` edge to an unclosed issue. It is derived from the
`bd list --all --json` the grid already makes — `issue/parse-blockers` keeps the
dependency EDGE records the parser used to drop, as a derived `:blocked-by` set, and
`:ephemeral` is parsed. `filter-pred` gains a 2-arity taking the full set, and `:ready`
REPLACES the status predicate; the status boxes render disabled and dimmed under it.
`ready=1` in the address, `:flag? true` in `filter-params`. New: ui-conventions §15.

**Why.** `bd ready` is the question an agent or a maintainer actually asks — what can I
pick up right now — and it was the one bd answer with no equivalent in the viewer. Doing
it in-process rather than shelling out to `bd ready` keeps the one-fork-per-render
property (the same trade monocle-ri0 holds for the closed filter) and it composes with
the grid's own sort, paging, tree and filters, which a merged id list from a second
command would not.

Every clause was MEASURED against bd 1.0.3 rather than read out of its help text, which
says only "open issues with no active blockers": `parent-child` edges do not block (an
open child of an open epic is ready, and so is the epic); a blocker stops blocking only
when CLOSED, not merely when not-open; wisps are excluded; a past `defer_until` leaves the
status `open` and the issue ready, so the status field is authoritative and needs no date
arithmetic; a dangling blocker id does not block.

**Cost.** This is a REIMPLEMENTATION of somebody else's predicate, and it will drift the
day bd changes its mind — silently, in the direction of showing the wrong work. That is
paid for with `^:integration ready-pred-agrees-with-bd-ready`, which runs `bd ready`
beside `ready-pred` over a seeded scratch workspace AND the repo's own and compares the
sets. It is a live oracle rather than a frozen fixture on purpose: a fixture would have
pinned today's answer and still gone quietly wrong. Verified at authoring time on four
workspaces (1117 issues, 33 ready between them) and in a browser against ../thread
(24 matches, identical ids to `bd ready`).

Two divergences from the CLI are deliberate: `bd ready` defaults to `-n 10` and a priority
sort, where the grid keeps the user's sort and its own paging. The FILTER is what is
mimicked, not the command's presentation.

Rejected: making `ready` a seventh status checkbox (it is a join, not a value, and ticking
it beside `closed` has no coherent meaning); ANDing it with the status filter (a status
tick could then only subtract from an open-only set — a click that silently does nothing);
and leaving the status boxes live but ignored (same silent no-op, which is why they are
disabled and dimmed instead).

## 2026-08-18 — The new-issue form's labels are the panel's control, on a draft

**Decision.** The create form's `Labels` text box (`comma, separated`) is gone. In its
place is the same control the detail panel's `＋ label` opens: chips for what the draft
carries, a `<datalist>`-backed field that suggests the workspace's labels pinned-first
and still takes one that does not exist, and a `×` per chip. `editors/label-control`
renders both; the panel and the form differ only in the JavaScript they hand it (which
signals, which URLs, and whether a remove asks first).

The set itself stays ONE signal (`nwlabels`, the comma-separated string bd takes), and
the arithmetic is the server's: `POST /issue/create/label` recomputes the list and
patches it back with the re-rendered chips. Nothing in the browser adds to the set or
removes from it (ui-conventions §11), even though there is no issue behind it yet and
so nothing is written.

`GET /issue/create` is new for the same reason `GET /issue/label` exists: the form is
shown by a signal, so without a fetch there is no moment to pay FR-016b's suggestion
read on. `＋ New issue` now sets the signal AND fetches, which is also what makes
`Cancel` honest — it clears signals and leaves the chips it discarded in a hidden form,
and the next open re-renders them from the (now empty) set.

**Why.** Reported as a bug (monocle-s5v): the form asked the user to remember what the
workspace's labels are called and to spell them the same way twice, next to a panel that
had offered them all along.

**Cost.** A label costs a round-trip where it used to cost a keystroke, and each one
re-renders the whole form. Two alternatives were rejected. Hanging a `<datalist>` on the
comma-separated box is the cheap version and is a broken control: the browser matches
options against the WHOLE field value, so it suggests nothing after the first comma and
replaces everything typed when a suggestion is picked. Doing the set arithmetic in the
attribute expression (`$nwlabels.split(',')…`) removes the round-trip and puts a second
implementation of the set's meaning where no test reaches it — the rule §11 exists for.

Two smaller consequences. The form's assignee suggestions moved onto the same fetch:
they were promised by `views/create-form`'s docstring and never passed, because the form
renders in the shell on EVERY page render and a workspace-wide read there is exactly
what FR-016b forbids — now they arrive on the open, with the pinned labels covering the
gap (FR-016c). And the `＋ label` control now hands the caret to the field it reveals in
BOTH places (ui-conventions §14); it hid its own trigger and left a keyboard user on
`<body>`, which was a gap in the panel too.

## 2026-08-18 — An edge type is named from the end you are standing on

**Decision.** `issue-panel/relation-kind` translates bd's `dependency_type` through a
per-direction table before it reaches the `rel-kind` column: `blocks` prints as
`blocked by` under **Dependencies** and `blocks` under **Dependents**, `parent-child` as
`child of` / `parent of`, and so on. A type the table does not carry keeps bd's own
spelling on both sides. A relative whose `status` is `closed` renders its id struck
through (`.rel-closed`).

**Why.** bd stores ONE directed edge per pair and hands the same `dependency_type` to
both ends of it, so printing the raw value made every row of both tables start with the
word `blocks` — including the Dependencies rows, where the relative is the one doing the
blocking. Half a sentence read as a whole one, and it was backwards half the time. Every
row now reads `<this issue> <kind> <that issue>`, which is the only reading under which
the column carries information. The strikethrough is the second half of the same
complaint: `Dependencies` is scanned to find out what is still in the way, and a list of
five blockers where four are done should answer that at a glance rather than by reading
five status words.

The directions are bd's, not invented here: `bd dep add A B --type=T` records "A depends
on B", so B lands in A's `dependencies`; `bd show --long` prints an issue's PARENT among
its DEPENDS ON edges (verified against bd 1.0.3, 2026-08-18), and `bd dep list
--direction=up -t tracks` is documented as "show what tracks <id>".

**Cost.** The table is a second vocabulary for something bd already names, and it will
drift: bd 1.0.3 offers ten edge types and Monocle can vouch for the grammar of three.
The fallback is the mitigation — an unknown type shows bd's word unchanged rather than a
guessed inverse — but it means the column is silently inconsistent, some rows in
Monocle's English and some in bd's. Deriving the inverse mechanically (prefixing "not"
or suffixing "-by") was rejected: `discovered-from` inverts to `led to`, which no rule
produces. And the strikethrough now overlaps the `status` column, which still spells
`closed` next to it; the column stays because `open`, `in_progress` and `blocked` are
three states the strikethrough cannot distinguish.

## 2026-08-18 — The new-issue form is pinned under the nav, not left in the flow

**Decision.** `.create-form` is `position: fixed`, held at `--mc-create-form-top`
(`--mc-nav-h` + the gap the bar reserves below itself) against the right edge, at
`--mc-pop-z` alongside the busy indicator and the copy toast. It keeps a
`--mc-create-form-max-h` of the viewport minus those same offsets, with `overflow-y:
auto`, so a short window scrolls the form rather than cutting Create off the bottom.
Nothing moved in the DOM and no JS was added.

**Why.** The ＋ control is pinned in the nav precisely because making an issue is not
something to scroll back for — but the form it opened stayed in the shell's normal flow
between `#notice` and the split, and scrolled away with the page. Pressed from anywhere
below the fold it was revealed *above* the viewport: the busy indicator flashed for the
suggestion read and nothing else appeared to happen, which reads as a broken button
rather than as a form somewhere off-screen. Reported that way.

Fixed positioning is rung (c) of the ladder and the whole fix fits there. It also leaves
every invariant the form depends on alone: the element stays where the page render put
it, so `#new-issue` is still a stable morph target and a failed create still patches it
with every entered value in place (FR-036), and `data-show` is still the only thing that
opens and closes it.

**Cost.** The form now floats over the grid instead of displacing it, so the rows behind
it are covered while it is open — acceptable, since it is anchored to the control that
opened it and Cancel is one click. It also has no backdrop, no focus trap and no Esc: a
click outside does not dismiss it, and the only way out is Cancel.

Two alternatives were rejected. A native `<dialog>` + `showModal()` buys Esc and the
focus trap, but it costs JS glue in both directions (§6) and puts the open state in DOM
state the server does not own — a failed create patches the form, and the dialog's
openness would have to survive a morph that `data-show` handles for free. Scrolling the
page to the form on open was cheaper still (one expression on the existing handler) but
yanks the user away from the row they were looking at, and Cancel cannot put them back.

## 2026-08-19 — The split-path list fetch stays held, and says so in its status

**Decision.** monocle-ri0 — delegate the closed filter to `bd` and take the toolbar's
type / assignee / label vocabulary from `bd types` plus one `bd sql` query — is **not
built**, and the issue moves from `open` to `deferred` so it stops surfacing in
`bd ready`. The design in the issue stands and is not re-opened; only the
implementation is declined. The trigger to build it is unchanged and still written
down: **the list actually feels slow in use**, or a workspace materially larger than
the 880-issue one the numbers came from.

**Why.** The measured win is 0.31s against 0.64s — 0.33s out of a 2s budget — and the
price is a second, deeper contract with bd. Principle I.3 makes bd's OUTPUT SHAPE the
thing Monocle depends on; `bd sql` reaches past that into its schema (`issues.assignee`,
the `labels` table), which a bd patch release may move with no CLI change to notice it
by. Buying a third of a second with a coupling that can break silently is the wrong
trade while nobody has reported the list as slow. The status change is the second half:
an issue that `bd ready` keeps offering reads as work someone declined to pick up, when
in fact it is work someone decided against, and the two should not look the same.

**Cost.** The row win — `bd list --json -n 0` at 0.07s against `bd list --all` at 0.64s
— stays unavailable, and stays unavailable *permanently* rather than partially: taking
it without the vocabulary work would narrow the filter dropdowns, dropping any assignee
or label used only on closed issues, and a filter control that omits a value in use
produces an empty result the user cannot explain. So there is no half of this to bank.
`deferred` also relies on someone re-reading the trigger rather than on the tracker
noticing the workspace grew; nothing here measures list latency, so the re-open is a
human judgment, exactly as the hold was.

## 2026-08-19 — bd's version is a per-process constant, and it sits in the nav

**Decision.** `bd --version` is read at most once per process — `client/version-memo`
hangs a `delay` on the `:beads/client` component, `client/version-info` derefs it — and
the number lands in the nav beside the freshness stamp (`bd 1.0.3`, with the whole
`--version` line in the title). The startup log line reads the same delay, so the
diagnostic and the chip are one fork, not two. A client with no memo reads THROUGH
rather than throwing, so a bare map in a test still renders a nav.

**Why.** bd's OUTPUT is Monocle's contract (Principle I.3), which makes the version of
the binary producing it a fact about the data on screen — and until now it was said
exactly once, into a log line the person looking at a wrong-looking issue does not have
open (research.md O2, monocle-4jc). The obvious alternative was the TTL store, beside
`vocabulary-cached`, and it was rejected on the difference between the two: the status
and type vocabularies change when someone edits `.beads/config.yaml`, which happens
while the server runs, whereas the version changes only when the binary is replaced —
and a binary replaced under a running process is not a change Monocle can act on. A TTL
would have bought a fork per day and a staleness question nobody asked.

**Cost.** `brew upgrade bd` while Monocle is running leaves the chip showing the old
number until a restart. That is the same property the startup log line already had, and
it is arguably the more useful reading — the running process really did start against
that bd — but it is a lie the moment the next request forks the new one, and nothing on
the page distinguishes the two. Second cost: an unparseable `--version` line falls back
to printing the whole line in a bar sized for six characters, so a future bd that
answers with a paragraph would push the nav around; the alternative was showing nothing,
which is indistinguishable from a healthy bd.

## 2026-08-19 — The activity feed reads a file, and says what that file omits

**Decision.** monocle-4r7 asked for "bead history / recent changes" and named two
candidates. Built: the **workspace activity feed** at `/activity`, off
`.beads/interactions.jsonl` (`beads/activity` parses, `web/activity` renders). Not built:
the per-issue timeline from `bd history`, which is a different feature off a different
source and is now its own issue. The page fetches nothing — plain links, no signals, no
morph target, nothing added to the JS glue — and the bar gains Issues/Activity links that
carry `?ws`. ui-conventions §16 records the pattern.

**Why a file at all.** Every other read here is a `bd` invocation, because Principle I.3
makes bd's OUTPUT the contract. bd has no workspace-wide history verb, and `bd history
<id>` answers a different question badly: per-issue, a FULL SNAPSHOT at every database
commit whether or not that commit touched the issue (41 entries, 1 distinct snapshot, for
an issue that never changed), and `Committer` hard-coded to the literal `beads`. The
JSONL is the only place bd records WHO changed WHAT, from what, to what. I.3's shape is
kept: path, field names, ordering and parse live in one namespace, and a failure is a
value, not an exception.

**What the measurement changed.** 4r7's research said this log records status and
priority. Re-measured 2026-08-19 against bd 1.0.3, driving one issue in a throwaway
workspace through every `bd update` verb: **assignee is logged too** — 9 such entries
already exist in ../thread's log. Still not logged: title, description, type, labels,
comments, and an issue being CREATED. That gap is rendered on the page, in the header,
including on the empty state — "no rows" and "nothing happened" are indistinguishable
otherwise, and a feed a reader trusts as complete makes a title edit look like it never
happened.

**Cost.** Three, all real. (1) The feed is blind to more than it shows, and no note fully
fixes that — someone will still read a quiet week as a quiet week. (2) The whole log is
parsed on every render even when the cap shows 100 rows: 890 entries in ../thread render
in 46 ms, so this is deliberate rather than unnoticed, but it is linear in a file that
only grows, and the fix when it stops being free is to read backwards from the end. (3)
Switching workspace from `/activity` lands on `/`, because `select-workspace` redirects to
a bare list page by design (US4 sc. 4); the alternative — teaching the redirect which page
asked — was not worth a second code path for a one-click return. A close reason is clamped
to two lines with the full text on the title attribute: a feed whose rows are paragraphs
is a document, not a log.

## 2026-08-24 — `ready` is the default view; absence of every filter is what asks for it

**Decision.** A request that names **no filter at all** — a bare `/`, which is how the app
opens — gets `ready=1`. A request that names any filter is taken at its word.
`views/view-params` decides it, so the page, `/grid` and `/panel` agree without any of
them knowing about the default.

**Why key presence, not value.** The off state had no spelling: `ready` is a flag, and the
toolbar turns it off by emptying the signal, which drops it from the query string. Once
absence means ON, "off" and "unstated" are the same string — unless the rule reads the
KEY. Every fetch the toolbar issues spells the whole filter set, blanks included
(`grid/signal-query-js`), so unticking `ready` sends `ready=` and that is a statement.
The alternative was giving the flag an explicit off value (`ready=0`) so the canonical
address could carry it; rejected as a new spelling in `query-string`, `view-params` and
the popstate reset for a state the session already holds.

**Cost, and it is real.** The canonical address a fetch stamps (`data-query`) drops blank
params, so after an untick the address is `?page=1` — indistinguishable from a fresh open.
**Reloading, or arriving from any full-page link, turns `ready` back on.** That is what a
default means here, and the ON state IS explicit in the address (`?page=1&ready=1`), so a
bookmark or a shared link of the ready view is faithful. If the untick ever needs to
survive a reload, the fix is the `ready=0` spelling above, not a cookie: the address is
this app's view state (ui-conventions §3).

## 2026-08-24 — `bin/monocle` prints the URL; opening the browser is `--open`

**Decision.** The launcher no longer opens the default browser. It starts the server (or
finds the running one), prints the URL as the last thing on its output, and exits;
`--open` asks for the old behaviour. `--no-browser` is still accepted — it now agrees with
the default — so an old habit does not fail.

**Why.** FR-018 made opening the browser the point of the command, and in practice the app
is already open in a window beside the terminal: every invocation stole focus and added a
duplicate tab, most often for the `?ws=` case where the command is really being used to
ASK for the URL of a project. Printing is the smaller act, and the one the caller can
build on.

**Cost.** FR-018 in `specs/001-bd-issue-list/spec.md` and the quickstart still describe the
old default; both are historical records of what 001 shipped and are not edited. A first
run is now two steps — read the URL, click it — which is the price of not taking an action
nobody asked for.

## 2026-08-27 — the active nav link is a link, and it is the reset

**Decision.** `nav/page-links` renders the entry for the page you are already on as an
`<a>` to itself (`/?ws=<path>`) rather than inert text, keeping `.nav-link-on` and
`aria-current="page"`. Clicking it returns the surface to how the app opens: filters and
search cleared, the side panel closed, folds expanded, `ready=1` back on, bd re-read.
Applies to both entries — Activity's self-link is a plain refresh of the feed — and it
also revives the Issues entry on `/issue/:id`, which passes `:page :issues` and was
therefore dead.

**Why.** The href was already being computed; the only thing between the reader and a
clean slate was the element being a `<span>`. `views/view-params` reads a request's
SILENCE as the default view, so the address needs no cleanup logic of its own — the
whole change is which tag wraps the label. It is also the one action the UI lacked: the
grid's `clear filters` is deliberately narrower (it spares `$gissue`, `$gws` and
`$gcollapsed`, and because it fetches with every filter named-as-empty it does not
restore the `ready` default), so nothing returned the view to its opening state.

**Cost.** It is a full page load, so the dragged panel width (`$panelw`) and the scroll
position reset along with everything else. That is right for a control meaning "start
over", and it is why the rung-(d) alternative — a `data-on:click` clearing every signal
in `view-signal-of`, then refetching both targets and pushing the address — was rejected:
rung (b) already works, and the generated expression would have to track the filter
tables forever. No `guarded-js` wrap either: a real navigation is already covered by glue
item 3's `beforeunload` listener, and wrapping would prompt twice. The test
`the-nav-links-pin-the-workspace-they-were-clicked-in` asserted the opposite rule
("the page you are on is text, not a link to itself") and was inverted.

## 2026-08-27 — `CLAUDE.md` is the agent file; `AGENTS.md` is a pointer

**Decision.** The repo went public, and the two agent-instruction files were carrying
the same content twice: the same generated beads block, the same Session Completion
steps, the same Version Control section. `CLAUDE.md` keeps all of it and `AGENTS.md`
shrinks to a pointer — what the project is, the four rules an agent must not violate
(bead content is published, you never push, version control is jj, `bd` is the tracker),
the test commands, and "read `CLAUDE.md`". The maintainer's jj and never-push rules stay
in the public file rather than moving to a git-ignored override.

**Why.** Claude Code loads `CLAUDE.md` natively, so the substantive content sits where
it is certain to be read; `AGENTS.md` is the cross-tool filename, and a pointer is
enough to route a non-Claude agent to the real file. Duplication is what let the files
drift in the first place — both said "There is **no remote**. Nothing to push, nothing
to pull" and "never run `git remote add`" after `origin` existed, in four places
between them plus the `vc-jj-no-remote` bd memory. One copy of a fact is one thing to
fix. The version-control rules stayed public because they read as useful context for a
PR author (the maintainer merges; don't expect a branch to be taken directly) and cost
nothing to a stranger, where hiding them would have split the file across two locations
for no reader's benefit.

**Cost.** `bd init` / `bd setup claude` regenerate a beads block into `AGENTS.md` on
every run, so the pointer will keep growing a generated tail; the file ends with a note
saying that block is not authoritative and should be deleted. `AGENTS.md`'s
non-interactive-shell guidance was not dropped — it moved into `CLAUDE.md` under
**Shell Commands**. And the public file now tells anyone reading it that the maintainer
uses jj and lands work by hand, which is a small amount of personal workflow on display
in exchange for not maintaining a second private file.

**Also fixed in the same pass**, found while checking the files against reality: the
architecture table was missing 9 of its 22 namespaces (`main`, `workspace`, all four
`beads/*`, `web` nav/grid/issue-panel) and is now verified complete against `src/`; the
intro still called Monocle a "viewer" after 002 gave it a write path; and neither file
mentioned that `.beads/issues.jsonl` is tracked, so `bd` writes — including comment
bodies and `bd remember` memories — are published. That last one is the rule with teeth:
it is how a private workspace's data reaches the internet.

## 2026-08-27 — /graph draws HTML nodes over an SVG edge layer

**Decision.** The graph page positions each bead as an absolutely positioned `<a>` and
draws only the edges in one `<svg>` beneath them. Not pure SVG.

**Why.** SVG has no text wrapping. The node is rich by decision — a two-line clamped
title plus label pills — and `<text>`/`<tspan>` would require the server to break lines,
which requires font metrics for a proportional font at a root size Pico chooses from the
viewport. It cannot have them, and any approximation is correct at exactly one window
width. Real anchors also mean `viewstate/open-issue-js` is reused verbatim (modifier
clicks keep their browser meaning), nodes are tab stops for free, and **no JS glue item
is added** — the glue file's "exactly THREE items" is untouched.

**Cost.** `<foreignObject>` was rejected: it solves the wrapping and reintroduces
everything else, since Pico's classless rules and focus order behave inconsistently in a
foreign-content subtree. Two layers also mean the node layer and the edge layer must agree
on a coordinate space, which is what the next entry is about. And there is no pan/zoom:
native scroll only, which is a real gap against `bd graph --html`'s D3 view — accepted for
a first version at the measured size (the largest real group is 8 boxes wide by 13 deep)
and filed rather than hidden.

## 2026-08-27 — the graph's box geometry is defined in Clojure, and CSS reads it

**Decision.** `layout/default-geometry` is the box model — node size, gaps, the band
budget — in rem-units. The server stamps it on the canvas as `--mc-graph-*` custom
properties and `app.css` reads those; `tokens.css` declares the graph's **colours** and
**no geometry**, with a comment saying why and naming the Clojure def.

**Why.** This is `--mc-nav-h`'s inversion (ui-conventions §9) forced harder. That token
exists because CSS cannot read one element's height into another's `top`. Here the server
must do arithmetic on the box — ranks, columns, edge anchors — and it cannot read a `rem`
token out of a stylesheet at all, because Pico picks the root font size from the viewport,
so a `rem` token has no server-side px value. There is exactly one place the number can
live. Writing it as the custom properties the component already reads (rather than raw
`width`/`height`) is the `labels/pill-attrs` precedent, and keeps the default appearance a
class rule.

**Cost.** A reader looking for the node size in `tokens.css` will not find it; the comment
block there points at the Clojure def. Declaring a fallback in `tokens.css` was
specifically rejected — a fallback is the silently-stale observation the rule exists to
prevent. The rem coordinate space also has two edges that only show up on screen and are
recorded in §17: an unqualified `stroke-width: 1.5` paints a 1.5rem band (fixed with
`vector-effect: non-scaling-stroke`), and `markerUnits="userSpaceOnUse"` sizes the
arrowhead in rem too (a marker 8 wide is an 8rem triangle). Both were found by looking at
the page, not by reading the code.

## 2026-08-27 — dependency arrows point blocker → blocked, and the ranking is NOT bd's

**Decision.** Both edge kinds descend: a parent ranks above its children, and a blocker
above what it blocks, with the arrowhead on the blocked end. One ranking pass serves both,
and the vertical axis reads as one thing — what must exist or be done first is above.

**Why.** `issue/parse-edges` returns the prerequisite as `:from` because bd's record says
`issue_id depends_on depends_on_id`, so the direction falls out of the wire shape rather
than being imposed. Ranking by both kinds is what makes the hierarchy legible, and
hierarchy is half of what the page was asked to show.

**Cost — and this is the part to not "fix" later.** `bd graph` ranks by `blocks` alone
("Layer 0 = no dependencies"), so its layers and Monocle's will disagree on any workspace
with parents. That is deliberate. Monocle is not claiming to reproduce `bd graph`: it
draws a filtered set including closed work, which `bd graph --all` cannot show at all
(it is open-only — measured, 6 nodes against this workspace's 137). This is the same class
of duplication as §15's recomputed `ready` and is precedented by it, but unlike `ready` it
is not trying to match bd's answer, so there is no oracle test for it and none should be
added.

## 2026-08-27 — one shared filter contract (`web.viewstate`), one page namespace each

**Decision.** The toolbar, the filter tables, the clear action, the panel-opening and
-dismissing expressions and the panel resizer moved out of `web.views` into
`web.viewstate`, with every function that hardcoded `"/"` taking a base url. `views` keeps
the list page; `web.graph` is the graph page.

**Why.** Two pages drive the same toolbar against different fragment endpoints, and the
user asked for the panel specifically to be common code. `open-issue-js` and `dismiss-js`
deliberately take no base — `/panel` is one endpoint serving both pages, which is the
point of there being one panel. One namespace rather than two, because `clear-filters-js`
and `open-issue-js` are both `signal-query-js` expressions over `extra-filters`; splitting
them would put the table in one file and half its consumers in another.

**Cost.** A large mechanical diff, and `views_test.clj` moved with it. The acceptance
criterion was that only aliases and the widened arities changed, no assertion — and the
suite reported the same 1232 assertions before and after. A further `web.page` namespace
for the shared furniture (`render-html`, `notice`, `create-form`, `resolve-request`,
`issue-panel`) was deliberately NOT done here: `web.activity` already reaches into `views`
for exactly those, so `web.graph` doing the same is the established shape, and folding a
second large move into a feature commit is how a refactor's breakage gets attributed to
the feature. Filed separately.

## 2026-08-27 — every signal is seeded on `<body>`, because a read creates it

**Decision.** The view-state seed (`grid/view-signals`) and the panel-width pair
(`viewstate/split-signals`) moved off `grid/view-shell` and `.issue-split` onto the
`<body>` tag, through a new `:signals` key on `views/page-shell`. `view-shell` still owns
the back/forward reset; it no longer owns a seed. `test-support/seed-order-violations`
asserts the invariant on the rendered HTML of both pages.

**Why.** Datastar's signal object is a Proxy whose `get` trap CREATES a missing signal —
as `""` — on first read. `data-signals__ifmissing` then finds the key present and seeds
nothing, silently, for the life of the page. So a seed placed below a reader is not late,
it is dead. This is what monocle-102 was: the nav's Graph link reads all thirteen
view-state signals with `data-attr:href`, the nav is rendered first, and the seed sat on
`view-shell` below it — so `$gws` was empty at every click, and a reader who arrived on a
`?ws=` deep link was moved to the DEFAULT workspace by an action that claims only to open
a record. `<body>` is the one element above every reader a page can have, and the shell
already seeded `$asof`/`$now` there for exactly this reason, with a comment saying so.

Hiccup sorts attributes alphabetically, so co-location does not help: `data-attr:` sorts
above `data-signals` on the same element. That is how `.issue-split`'s `$pdrag` had the
same defect — benign only because `""` and `0` are both falsy.

**Rejected: plain `data-signals` on `view-shell`.** One character shorter and it would
overwrite the empty values. But it re-applies whenever the element is reprocessed, which
is the hazard the 2026-08-15 entry banned it for, and it leaves the ordering trap armed
for the next signal. Ordering is the actual rule; the fix should be the rule.

**Cost.** `page-shell` now knows that pages have signals, and two call sites pass a merged
map. The seed for a page-local concern (the resizer) is no longer next to the element that
uses it — `split-signals` carries a docstring saying why. The invariant is only as good as
the eager/lazy attribute split in the checker: `data-on:*` is excluded as lazy, and a
future Datastar plugin that evaluates at load without matching `data-` + a bare name
would slip past it.

## 2026-08-27 — bd 1.2.2: comment inlining became opt-in, and the field ceiling moved

**Decision.** `client/show-issue` passes `--include-comments`. Monocle now requires
**bd 1.2.2** and no longer runs against 1.0.3.

**Why.** bd 1.2.2 stopped inlining the `comments` array in `bd show --long --json`:
it returns `comment_count` and omits `comments` entirely. The panel reads its
conversation from that inline array, so under 1.2.2 every issue rendered as having no
comments — not as unread, as *absent*. `--include-comments` restores a byte-identical
array, so `parse-comments` is untouched, and it still costs ONE fork, which is why it
beats the obvious alternative of calling `bd comments` separately whenever
`comment_count` is positive. The flag does not exist in 1.0.3, so this is the release
that drops it; the README and `CLAUDE.md` say 1.2.2 now.

The `client/comments` oracle earned itself here. Its docstring predicted this exact
failure — "if bd stops inlining, that test fails instead of the panel quietly showing
no comments" — and that is what happened: six `^:integration` failures named the
regression the moment the binary changed, and no unit test could have, because the
whole point is what the real `bd` returns.

**Cost.** `MAX_FIELD_BYTES` no longer means what its name implies. 65535 was the width
of Dolt's TEXT column (002 research M2); re-measured against bd 1.2.2 / Dolt 2.3.1,
65536 bytes are accepted and so are 1 000 000 — the column widened. The constant is
kept at 65535 as a deliberate cap rather than raised blindly, because past roughly a
megabyte the binding constraint becomes ARG_MAX, which fails far more rudely than our
own pre-check message. The `^:integration` assertion that bd refuses 65536 was
INVERTED rather than deleted, so the new measurement is recorded where the old one
was. What the value should actually be is `monocle-jde`.

Upgrading also moved the Dolt dependency to 2.3.1 and required `bd migrate` to lift
the stored schema version from 1.0.3 to 1.2.2. A separate casualty of going public:
`bd doctor` reported the repo fingerprint as belonging to a different repository,
because adding the GitHub remote changed the URL the fingerprint is derived from
(`62fd069b` → `014977c1`). `bd migrate --update-repo-id` is the documented remedy and
is safe here only because no other clone of the Dolt database exists.
