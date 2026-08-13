# Contract — HTTP routes

Monocle's external interface is HTML over HTTP on `localhost:7410`. There is no JSON
API; the UI contract *is* the route table plus the morph targets it returns.

**Route shapes compile at server start** — adding or changing a route needs `(reset)`,
not just a namespace reload (`CLAUDE.md`, `ui-conventions.md` §8).

## Route table

| Method | Path | Returns | Morph target(s) |
|---|---|---|---|
| GET | `/` | Full page: shell + nav + grid + panel | — (full load) |
| GET | `/grid` | Grid fragment | `#issue-grid` |
| GET | `/panel` | Panel fragment | `#issue-panel` |
| GET | `/issue/:id` | Full standalone page for one issue | — (full load) |
| POST | `/workspace/select` | Redirect to `/` for the chosen workspace | — |
| POST | `/workspace/add` | Redirect to `/`, or re-render the form with an error | — |
| GET | `/healthz` | `ok` — used by the launcher's already-running probe | — |
| GET | `/assets/*` | Static resources, content-versioned | — |

`/` and `/grid` embed the output of the **same** function; likewise `/`, `/panel`, and
`/issue/:id` for the panel body. Writing a second renderer for a fragment is prohibited
(Principle V).

## Query parameters

Shared by `/`, `/grid`, and `/panel`. Every one is optional; every one round-trips
through `$g*` signals and the stamped `data-query` attribute.

| Param | Values | Maps to |
|---|---|---|
| `q` | free text | `bd list --title-contains` (case-insensitive) |
| `status` | `open`, `in_progress`, `blocked`, `deferred`, `closed`, `all`, or comma-separated | `--status` (`all` → `--all`) |
| `type` | `bug`, `feature`, `task`, `epic`, `chore`, `decision`, … | `--type` |
| `priority` | `0`–`4` | `--priority` |
| `assignee` | name | `--assignee` |
| `label` | one label | `--label` (**AND** semantics — the UI says so) |
| `sort` | `priority`, `created`, `updated`, `closed`, `status`, `id`, `title`, `type`, `assignee`, **`date`** | orders **roots**; children sort among siblings |
| `dir` | `asc`, `desc` | |
| `page` | integer ≥ 1 | *N*-th slice of **roots**, each with all descendants |
| `issue` | issue id | selects the open issue for `#issue-panel` |
| `ws` | canonical workspace path | overrides the session's active workspace |

`sort=date` is the status-aware column (FR-002b).

**Every list request fetches the workspace's full issue set** and applies all of these
in-process, because the tree needs ancestors present whether or not they match
(FR-024a, research.md D11). The parameters above describe the *view*, not a `bd`
command line.

**Encoding**: the server builds the canonical query string with every value
URL-encoded — these strings land in `href`s *and* inside single-quoted JS string
literals in `data-on:*` attributes, where a raw quote is reflected XSS (Principle VI).

## Response contracts

### `GET /grid`

`200 text/html`. One top-level element:

```html
<div id="issue-grid" class="monocle-grid" data-query="?status=open&sort=priority&page=1">
  …toolbar, pagination, table…
</div>
```

- The `id` is **mandatory** — a fragment whose top-level element has no id silently
  no-ops (`ui-conventions.md` §3).
- `data-query` is the canonical query string; the glue mirrors it into `pushState`.
- The fragment MUST NOT emit `data-signals` for view-state signals — they live on the
  shell and re-emitting resets the user (Principle V.5).

Each row carries its selection mirror and its tree depth:

```html
<tr class="grid-row depth-1" data-class:selected="$gissue==='thread-biuh.5'">
```

with the id written by `cheshire/generate-string`, never raw interpolation. Depth is a
class, not an inline `style` — indentation is CSS driven by tokens (Principle VII), and
depth 0–2 are the observed range. A context row (shown only because a descendant
matched, FR-002f) carries an additional class marking it as non-matching.

### `GET /panel`

`200 text/html`. One top-level element, `#issue-panel`, in one of three states:

| State | When | Contains |
|---|---|---|
| empty | no `issue` param | a hint that selecting a row opens it here |
| issue | id resolves | full detail + "open full page" link to `/issue/:id` |
| not found | id absent from the workspace | the id, the workspace, and a way back (FR-035) |

Long-form fields render in a monospace block preserving line structure (FR-030); no
Markdown interpretation (Out of Scope). Relatives render as id + title + relationship
only (FR-031).

### `GET /issue/:id`

`200 text/html` full page — the target of FR-032's "open full page in a new tab" and
of every row's ordinary `href`, so middle-click and copy-link work (FR-038).

`404` with the same not-found body when the id is absent from the active workspace.

### Error responses

A failed `bd` invocation is **not** an HTTP error. The route returns `200` with an
error state rendered into the morph target, because the fragment must land somewhere
the user can see it (FR-005). The response names what failed, includes stderr, and
leaves the surrounding UI operable (FR-005c).

`500` remains for genuine server faults, handled by the existing exception middleware.

## Busy indicator

Every fetching control carries `data-indicator:fetching`. A CSS rule on
`data-class:loading` with a ~300ms `transition-delay` provides FR-005b's threshold —
rungs (c)+(d), no JS (research.md D8, M7).

## JS glue contract

`resources/public/js/monocle.js` — exactly **two** items, enumerated in its header
(FR-039, Principle III.3):

1. Keyboard/focus bookkeeping — moves a roving row selection, `Enter` clicks the
   selected row's link, `Escape` dismisses the panel.
2. `pushState` mirroring — a `MutationObserver` on `[data-query]`, with a
   `replaceState` normalization of the initial entry so Back does not push spuriously.

Neither renders data, derives a value, or knows a signal name. A third item is a
design decision requiring a `docs/decisions.md` entry, not an implementation detail.
