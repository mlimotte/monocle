# Feature Specification: Read-Only Beads Issue List

**Feature Branch**: `001-bd-issue-list`
**Created**: 2026-08-13
**Status**: Shipped
**Input**: User description: "The project will be a viewer/editor for `bd`. So a view of `bd list` with drill down, sorting, filtering, and CRUD type activities. All of which will be implemented by shelling to use `bd`. We'll need a bash wrapper to launch it — `bin/monocle`. This starts a server and opens chrome to that page. I have multiple bd databases (e.g. this dir, ../thread, ../other/otherdb, etc). So first thing is a top nav, with a drop down to switch between them or add a new one. A local (in this dir) config file (JSON) can contain the list of projects/bd-databases (what is the right terminology for a "bd database"?). This first step should be a read only view of `bd list`. ../thread has some Datastar "grid" component that I think you can re-use."

## Terminology

The user asked what a "bd database" is properly called. `bd` itself uses three
distinct terms, and they are not interchangeable:

| Term | What it means in `bd` | Evidence |
|---|---|---|
| **workspace** | A project directory containing a `.beads/` directory — the unit you switch between. | `bd federation` manages "peer-to-peer federation with other workspaces" |
| **repo root** / **beads dir** | The directory pair that locates a workspace (`~/projects/thread` and `~/projects/thread/.beads`). | `bd context` prints both under "Repository" |
| **database** | The Dolt database backing one workspace (here: `monocle`, served at `127.0.0.1:3308`). | `bd context` prints `database: monocle` under "Backend" |

**This spec uses "workspace"** for the thing a user selects from the dropdown. A
workspace is identified by its root directory; the database is an implementation
detail of that workspace and is never shown to the user.

## Clarifications

### Session 2026-08-13

- ~~Q: `bd list` has `--limit` but no offset flag. How much sorting/filtering/paging is delegated to `bd` versus computed in Monocle? → A: Delegate what `bd` supports; full fetch only for the status-aware date sort.~~ **Superseded by the hierarchy answer below** — delegation cannot produce a tree. Retained because it records why the question was asked and what the flat-list answer was.
- Q: Should the list support keyboard navigation, given the one-file JS glue budget? → A: Yes — arrow/j-k to move, Enter to open, Escape to dismiss; one justified glue item.
- Q: How long before a `bd` call is considered hung, and what does the user see while waiting? → A: 10s hard timeout with the process killed; busy indicator after ~300ms via CSS on Datastar's in-flight attribute.
- Q: What makes two submitted workspace paths the same workspace? → A: Full canonicalization — expand `~`, make absolute, resolve symlinks, strip trailing slashes; the canonical path is the identity, the user's label is what's displayed.
- Q: Should the list be hierarchical, and if so how do sort and paging interact with it? → A: Yes — children indented under parents. Sort and paging apply to top-level issues only; children always follow their parent. **This supersedes the query-delegation answer above**: the tree needs the full issue set, so filtering, sorting, and paging all move in-process (FR-024a).

## User Scenarios & Testing *(mandatory)*

### User Story 1 - See the issues in the current workspace (Priority: P1)

A developer runs one command and, seconds later, is looking at the issues in the
project they launched from — the same set `bd list` would print, but as a scannable
table instead of terminal output they have to re-run and re-read.

**Why this priority**: This is the entire point of the product. Without it there is
nothing to switch between, sort, or drill into. It is also the smallest thing that is
independently useful: a developer who never adds a second workspace still gets value.

**Independent Test**: From a project directory containing `.beads/`, run the launcher
and confirm a browser shows a table of that project's issues, with every issue the
workspace holds either displayed or excluded by a filter the UI shows.

**Acceptance Scenarios**:

1. **Given** a workspace with open issues, **When** the user opens Monocle, **Then**
   the issue list shows one row per issue with at least id, status, type, priority,
   title, assignee, its labels as badges, and one date labelled with the event it
   represents.
1a. **Given** a closed issue, a started-but-open issue, and an issue that is neither,
   **When** the list is shown, **Then** their date cells read "closed …", "started …",
   and "created …" respectively.
1b. **Given** a workspace whose issues nest three levels deep, **When** the list is
   shown, **Then** each child appears indented directly beneath its parent, and the
   three depths are visually distinguishable.
2. **Given** a workspace whose issues are all closed, **When** the user opens Monocle,
   **Then** an explicit "no open issues" empty state appears — not a blank table.
3. **Given** an issue was created or closed by the `bd` CLI after the page was loaded,
   **When** the user refreshes or re-requests the list, **Then** the change is visible
   (the view never serves stale issue data from a cache).
4. **Given** `bd` returns a non-zero exit status, **When** the list is requested,
   **Then** the user sees the failure and its message, not an empty or partial table.

---

### User Story 2 - Switch between workspaces from the top nav (Priority: P2)

The developer keeps several Beads-tracked projects (this one, `../thread`,
`../other/otherdb`). They pick a different one from a dropdown in the top nav and the list
re-renders for that workspace, without restarting anything.

**Why this priority**: It is what makes Monocle a viewer rather than a per-project
script, and it is the user's stated "first thing". It depends on US1 having something
to show, but it ships independently once US1 exists.

**Independent Test**: With two known workspaces configured, select each in turn and
confirm the list contents match `bd list` run in the corresponding directory, and that
the nav shows which workspace is active.

**Acceptance Scenarios**:

1. **Given** two or more configured workspaces, **When** the user opens the dropdown,
   **Then** all configured workspaces are listed with human-readable labels and the
   active one is visibly marked.
2. **Given** the user selects a different workspace, **When** the selection completes,
   **Then** the issue list shows that workspace's issues and the selection survives a
   page reload within the same browser session.
3. **Given** a configured workspace whose directory no longer exists or no longer
   contains `.beads/`, **When** it is selected, **Then** the user sees a specific error
   naming the path and the problem, and can switch back to a working workspace.
4. **Given** no workspace has been selected yet, **When** Monocle is opened, **Then**
   it defaults to the workspace of the directory the launcher was run from, if that
   directory is a workspace.

---

### User Story 3 - Drill into an issue beside the list (Priority: P3)

The developer clicks a row and the issue opens in a **detail panel to the right of the
list**, which stays visible. They read the description, design, acceptance criteria,
notes, dependencies, and comments, click the next row, and read that one — scanning a
set of issues without ever losing the list or their place in it. When one issue
deserves a window of its own, they open it full-page in a new tab.

**Why this priority**: This is the first capability the list alone cannot provide. `bd
list` shows a title; the substance of an issue lives in the long-form fields, and
reading them is the main reason to open a viewer instead of running the CLI. Beside the
list rather than instead of it, because the common act is comparing several issues, and
a full-page detail turns that into a series of round trips through the back button. It
depends only on US1.

**Independent Test**: From the list, click through several rows in succession and
confirm each renders in the side panel with the list still showing, then open one
full-page in a new tab and confirm it stands alone.

**Acceptance Scenarios**:

1. **Given** the issue list, **When** the user activates a row, **Then** the issue's
   detail appears in a panel alongside the list — description, design, acceptance
   criteria, notes, labels, parent, dependencies, and timestamps — and the list remains
   visible with that row marked as selected.
2. **Given** an issue is open in the panel, **When** the user activates a different
   row, **Then** the panel swaps to the new issue, the list does not reload or move,
   and scroll position is preserved.
3. **Given** an issue is open in the panel, **When** the user chooses "open full page",
   **Then** that issue opens in a new tab as a standalone page at its own address,
   leaving the original list-plus-panel untouched.
4. **Given** an issue with comments, **When** it is shown, **Then** the comments are
   listed with their authors and times.
5. **Given** an issue whose long-form text contains blank lines, indentation, and
   code-like passages, **When** it is displayed, **Then** its line structure is
   preserved and legible.
6. **Given** an issue with a parent or dependencies in the same workspace, **When** it
   is shown, **Then** those relatives are listed by id, title, and relationship, and
   activating one opens it in the panel.
7. **Given** an issue is open in the panel, **When** the user reloads the page or
   shares the address, **Then** the same list state and the same open issue are
   restored.
8. **Given** an issue is open in the panel, **When** the user dismisses the panel,
   **Then** the list reclaims the full width and the address no longer names an issue.
9. **Given** an issue id that does not exist in the active workspace (deleted, or the
   user changed workspaces), **When** its detail is requested, **Then** a specific
   not-found state appears in the panel naming the id and workspace, leaving the list
   usable.
10. **Given** the list has focus, **When** the user presses down/up (or `j`/`k`),
    **Then** the selected row moves and scrolls into view; **When** they press `Enter`,
    **Then** that issue opens in the panel; **When** they press `Escape`, **Then** the
    panel is dismissed.
11. **Given** a row, **When** the user middle-clicks it or copies its link address,
    **Then** it behaves as an ordinary link to that issue's full-page address.

---

### User Story 4 - Sort and filter the list (Priority: P4)

The developer narrows a several-hundred-issue workspace down to what they care about —
by status, type, priority, assignee, or a text match — and orders it by the column that
matters right now.

**Why this priority**: With 869 issues in `../thread`, an unfiltered list is a wall.
But an unsorted, unfiltered list is still readable and useful, so this is the last
increment of the read-only slice.

**Independent Test**: Apply each control against a workspace with a known issue mix and
confirm the resulting rows are the expected subset; where a control corresponds to a
`bd list` flag, the two agree.

**Acceptance Scenarios**:

1. **Given** the list is displayed, **When** the user sorts by a sortable column,
   **Then** rows reorder accordingly and the active sort column and direction are
   visible.
2. **Given** the list is displayed, **When** the user applies a filter, **Then** only
   matching issues remain, the active filters are visible, and a single action clears
   them.
3. **Given** a filter matches nothing, **When** it is applied, **Then** an empty state
   explains that filters are hiding everything and offers to clear them.
4. **Given** sorting or filtering is active, **When** the user switches workspaces,
   **Then** the view does not silently show the new workspace under a stale filter
   without saying so.
5. **Given** a sort is applied, **When** the list renders, **Then** top-level issues are
   reordered while every child stays directly beneath its own parent (FR-002e).
6. **Given** a filter that matches only a depth-2 child, **When** it is applied,
   **Then** that child is shown beneath its parent and grandparent, both marked as
   context rather than matches, and the reported count is 1 (FR-002f).
7. **Given** a page of results, **When** the user advances a page, **Then** the boundary
   falls between top-level issues — no parent has its children split across pages.

---

### User Story 5 - Register a new workspace (Priority: P5)

The developer starts tracking a new project with `bd` and adds it to Monocle's
dropdown without hand-editing a file.

**Why this priority**: Real, but a one-time action per project, and until it exists the
config file can be edited by hand. Deferring it blocks nothing else.

**Independent Test**: Add a directory through the UI, confirm it appears in the
dropdown immediately and is still there after a restart.

**Acceptance Scenarios**:

1. **Given** the user supplies the path of a directory containing `.beads/`, **When**
   they submit it, **Then** it is added to the configured list, becomes selectable, and
   persists across restarts.
2. **Given** the user supplies a path that does not exist or contains no `.beads/`,
   **When** they submit it, **Then** it is rejected with a message saying which check
   failed, and the configured list is unchanged.
3. **Given** the user supplies a path already configured, **When** they submit it,
   **Then** it is not duplicated and the existing entry is selected instead.
4. **Given** a workspace configured as `/Users/me/projects/thread`, **When** the user
   submits `~/projects/thread`, `./thread` from the parent directory, a trailing-slash
   variant, or a symlink pointing at it, **Then** each is recognized as the existing
   entry rather than added again.

---

### Edge Cases

- **`bd` is not installed or not on `PATH`** → a startup-level error naming the missing
  command, not a per-request stack trace.
- **The Dolt shared server backing a workspace is not running** → the `bd` failure text
  is surfaced verbatim; Monocle does not attempt to start or repair it. If `bd` hangs
  rather than failing, the 10s timeout (FR-005a) ends it and says so.
- **A `bd` call that succeeds but takes longer than a moment** (the ~0.55s full-set
  fetch, a cold Dolt connection) → the busy indicator appears after ~300ms; the result
  still renders normally when it arrives.
- **The workspace config file is missing** → Monocle starts with only the launch
  directory as a workspace and offers to register more; it does not fail to start.
- **The workspace config file is present but malformed** → Monocle starts, reports that
  the config could not be read, and does not overwrite it with a fresh one.
- **Two workspaces use the same issue prefix** (e.g. both produce `bd-1`) → issue ids
  are only ever meaningful within the active workspace; nothing cross-references them.
- **A very large workspace** (~900 issues) → the list remains usable; see SC-002. Every
  interaction pays the full-set fetch (~0.55s, 2.4 MB) because the tree needs it
  (FR-024a).
- **A filter whose `bd` semantics differ from the obvious local reading** (label AND vs
  OR — `bd` offers both `--label` and `--label-any`; case sensitivity of
  `--title-contains`) → `bd`'s behavior wins and the UI says which it is (FR-024c).
- **A filter that matches a deep child but not its parent or grandparent** → both
  ancestors render as context rows, visibly distinct from matches, so the child keeps
  its place in the tree (FR-002f).
- **A top-level issue with many children** (16 is the observed maximum in `../thread`)
  → its whole subtree stays on one page; page size counts top-level issues, so row
  counts vary between pages (FR-002e).
- **A child whose parent is absent from the workspace entirely** (zero observed in
  `../thread`, but a `bd` delete could produce one) → it renders at top level rather
  than disappearing, since a row that exists must be reachable.
- **A parent/child cycle, or an issue that is its own ancestor** → tree assembly must
  terminate; the cycle is broken and the affected issues rendered at top level rather
  than hanging the request.
- **Issue text containing newlines, very long titles, or HTML-like characters** → is
  displayed as text, never interpreted as markup.
- **An issue is closed or deleted by the CLI while its detail panel is open** → the next
  request reflects reality; a deleted id yields the not-found state, not a stale render.
- **An issue whose description is tens of kilobytes** (real: `thread-gmdn`) → the detail
  view stays navigable; the page does not become the bottleneck.
- **A dependency pointing at an issue in another workspace or an unknown id** → shown as
  the raw id without a working link, rather than a broken navigation.
- **An issue carrying many labels, or one very long label** → badges wrap within the row
  rather than widening the table or truncating the title column out of view.
- **A closed issue with no `closed_at`** (zero in `../thread`, but not guaranteed
  elsewhere) → falls back through started → created rather than showing a blank cell,
  and the cell says which date it settled on (FR-002c).
- **A date in the future, or a very old one** → renders as a relative time without
  breaking the column (no "in -3 days"); the absolute timestamp remains inspectable.
- **A narrow viewport with the detail panel open** → the list and panel remain usable;
  the page never scrolls horizontally.
- **The workspace is switched while a detail panel is open** → the panel does not keep
  showing an issue from the previous workspace; the address stops naming it.
- **The port Monocle wants is already in use** → the launcher does not start a second
  server; see FR-018.
- **The workspace directory is a subdirectory of another workspace** → the workspace is
  whatever `bd` itself resolves from that directory; Monocle does not re-implement the
  lookup.
- **A configured workspace's symlink is repointed after registration** → identity was
  captured at canonicalization time, so the entry still names the original target; the
  reachability check (FR-012) is what surfaces the divergence.
- **A path that canonicalizes into a form the user will not recognize** (macOS
  `/var` → `/private/var`) → the selector shows the display label, never the raw
  canonical path (FR-015b).

## Requirements *(mandatory)*

### Functional Requirements

**Issue list (US1)**

- **FR-001**: The system MUST display the issues of the active workspace as a table,
  one row per issue.
- **FR-002**: Each row MUST show at minimum: issue id, status, type, priority, title,
  assignee, labels, and one status-aware date (FR-002b).
- **FR-002a**: An issue's labels MUST be rendered as discrete badges (pills), one per
  label, not as a comma-joined string — so a row's labels are scannable at a glance and
  a single label is individually recognizable. An issue with no labels MUST render no
  badges and no placeholder.
- **FR-002b**: The list MUST carry **one** date column, showing the most recent
  lifecycle event for that row:

  | Row state | Date shown |
  |---|---|
  | closed | `closed_at` |
  | started, not closed | `started_at` |
  | neither | `created_at` |

  Because the column mixes three fields, **each cell MUST say which event it is**
  ("closed 3d ago", "started 2d ago", "created 5w ago"); a bare date under a generic
  header is ambiguous and does not satisfy this. The relative form is what the cell
  shows; the exact timestamp MUST remain available on the row (e.g. on hover) and in
  the detail panel.
- **FR-002c**: An issue missing the date its state calls for MUST fall back down the
  chain (closed → started → created) rather than render an empty cell, and MUST label
  whichever date it actually shows.
- **FR-002d**: The list MUST render as a **tree**: a child issue appears indented
  beneath its parent, not as a sibling row elsewhere in the table. `../thread` is three
  levels deep (312 top-level, 277 at depth 1, 283 at depth 2), so indentation MUST
  distinguish at least three levels legibly.
- **FR-002e**: **Sorting and paging apply to top-level issues only.** A child's
  position is determined by its parent, never by the sort; children are ordered among
  themselves by the same sort key. A page therefore contains *N top-level issues plus
  all their descendants* — never a parent whose children were split across a page
  boundary.
- **FR-002f**: When a filter matches a child but not its ancestors, the ancestors MUST
  still be shown, marked as context rather than as matches, so the child keeps its
  position in the tree. A matching issue MUST never be displayed without its lineage.
  The count of matches reported to the user counts **matches**, not context rows.
- **FR-003**: Monocle owns its own view. `bd list`'s behavior (open issues by default,
  its column choice, its ordering) is the **starting default, not a contract** —
  Monocle MAY choose its own fields, ordering, grouping, and filters, and MAY diverge
  from `bd list` wherever that serves the reader better. The binding constraint is
  narrower: **no silent exclusion.** Any rule that keeps an issue out of the displayed
  set MUST be visible in the UI and reversible by the user.
- **FR-004**: The system MUST obtain all issue data by invoking `bd` in the active
  workspace's directory at request time, and MUST NOT store or cache issue data between
  requests.
- **FR-005**: When `bd` exits non-zero, times out, or emits unparseable output, the
  system MUST show an error state that includes the failure message; an empty table is
  never an acceptable representation of a failure.
- **FR-005a**: Every `bd` invocation MUST be bounded by a **10-second timeout**, after
  which the process is killed and the error state names the timeout and the command
  that hit it. (Measured worst case is 0.55s, so 10s is a hang detector, not a
  performance budget.)
- **FR-005b**: Any request still in flight after roughly **300ms** MUST show a busy
  indicator, so a slow query is visibly acknowledged rather than looking ignored. This
  MUST be driven by the declarative in-flight state plus CSS — rungs (c)/(d) of the
  decision ladder — and MUST NOT add a JS glue item beyond the one in FR-039.
- **FR-005c**: An error or timeout MUST leave the rest of the UI usable: the workspace
  selector still switches, filters still clear, and no in-flight flag remains stuck.
- **FR-006**: The system MUST show a distinguishable empty state when the workspace
  genuinely has no matching issues.

**Launcher (US1 dependency)**

- **FR-018**: The system MUST provide a `bin/monocle` command that starts the server
  and opens the user's **default browser** at the application URL. If a Monocle server
  is already serving that URL, it MUST open the browser against the running instance
  rather than starting a second server.
- **FR-019**: `bin/monocle` SHOULD resolve the workspace from the directory it was
  invoked in, so that running it inside a project opens that project's issues.
- **FR-020**: `bin/monocle` MUST report a clear, actionable message and exit non-zero
  when a prerequisite is missing (no `bd`, no Java/Clojure runtime). If no browser can
  be opened, it MUST still start the server and print the URL rather than fail.

**Workspace switching (US2)**

- **FR-007**: The system MUST present a top navigation bar containing a workspace
  selector, on every page.
- **FR-008**: The selector MUST list every configured workspace by a human-readable
  label and MUST indicate which one is active.
- **FR-009**: Selecting a workspace MUST re-render the issue list for that workspace
  without restarting the application.
- **FR-010**: The active workspace MUST persist across page loads within a browser
  session.
- **FR-011**: On first load with no prior selection, the system MUST default to the
  workspace containing the directory the server was launched from, when that directory
  resolves to a workspace; otherwise to a message page to "Choose a workspace" using the nav above.
- **FR-012**: Selecting a workspace that is unreachable (missing directory, missing
  `.beads/`, `bd` failure) MUST produce a specific error naming the path and MUST leave
  the user able to select a different workspace.

**Issue detail (US3)**

- **FR-028**: Activating a row MUST open that issue's detail in a **panel beside the
  list**, with the list remaining visible and the active row marked as selected.
  Switching issues MUST replace the panel's contents without reloading or
  repositioning the list.
- **FR-029**: The detail MUST show every field `bd` reports for that issue — see the
  field inventory under Key Entities — including the long-form description, design,
  acceptance criteria, and notes, plus labels, parent, dependencies, dependents,
  timestamps, and comments. Fields `bd` omits because they are empty MUST be omitted
  or shown as empty, never as a literal "null".
- **FR-030**: Long-form text MUST preserve its line and paragraph structure as authored;
  it MUST be displayed as text (with monospace font) and MUST NOT be interpreted as markup or executed.
- **FR-031**: Related issues (parent, children, dependencies, dependents) MUST be shown
  as **id, title, and relationship type only** — never as their full embedded records —
  and activating one MUST open it in the panel. (`bd show --long --json` inlines each
  relative's entire record, descriptions and close reasons included; rendering that
  verbatim would bury the issue the user actually asked for.)
- **FR-032**: An issue MUST also be openable **full-page in a new tab**, at its own
  address scoped to workspace and issue id, from a control in the panel.
- **FR-033**: The address MUST carry both the list state (sort, filter, page) and the
  open issue, so that a reload or a shared link restores the same list *and* the same
  open panel.
- **FR-034**: Dismissing the panel MUST return the list to full width and remove the
  issue from the address.
- **FR-035**: Requesting an issue id absent from the active workspace MUST produce a
  not-found state naming the id and workspace, leaving the list usable.
- **FR-036**: The detail MUST be read-only and MUST re-read the issue from `bd` on each
  request, subject to FR-004.
- **FR-037**: The list MUST be keyboard-navigable: down/up (and `j`/`k`) move the
  selected row, `Enter` opens the selected row in the detail panel, and `Escape`
  dismisses the panel. The selected row MUST be visibly marked and MUST scroll into
  view when selection moves beyond the viewport.
- **FR-038**: Keyboard navigation MUST NOT replace pointer or link behavior: rows
  remain real links so that click, middle-click, and copy-link-address keep working
  (FR-032's full-page address is what they resolve to).
- **FR-039**: This feature sanctions exactly **two** JS glue items, both named in
  `docs/ui-conventions.md` §6 as legitimate, and both MUST be enumerated and justified
  in the glue file header:
  1. **Keyboard and focus bookkeeping** (FR-037) — selection movement and scroll-into-view.
  2. **`pushState` mirroring** (FR-033) — reflecting list state and the open issue into
     the address, and reparsing on back/forward, because the declarative layer has no
     history primitive.

  Neither may render data, derive a value, or own application state: which issue is
  open lives in the address, not in the glue. Any third item is a new decision, not an
  implementation detail.

**Sorting and filtering (US4)**

- **FR-021**: The system MUST let the user sort the list by at least: priority, status,
  type, id, title, assignee, created time, updated time, and the status-aware date
  column (FR-002b), in both directions. Sorting is scoped per FR-002e.
- **FR-021a**: Sorting by the status-aware date column MUST order rows by the value each
  one actually displays. No `bd list --sort` key expresses it (`created`, `updated`,
  `closed` exist; `started` does not, nor does any computed column), so it is computed
  in-process like every other sort under FR-024a.
- **FR-022**: The system MUST let the user filter by at least: status, issue type,
  priority, assignee, label, and a case-insensitive text match on title.
- **FR-023**: Active sort and filter state MUST be visible, clearable in one action,
  and MUST survive a page reload.
- **FR-024**: Sorting and filtering MUST be evaluated against the workspace's full
  matching set, not only the rows currently on screen.
- **FR-024a**: **The tree requires the workspace's full issue set.** Because ancestors
  must be present whether or not they match (FR-002f), and because `bd list --json`
  emits a flat array with no `children` and `--parent` accepts only one id at a time,
  Monocle MUST fetch the full set for the active workspace and assemble the tree,
  filter, sort, and page in-process. Delegating a filter to `bd` would return a flat
  result whose parents are missing, which cannot be rendered as a tree.

  This **supersedes the earlier delegation decision** (Clarifications, 2026-08-13
  Q1), which was taken before hierarchy was in scope. `bd` flags remain the
  authoritative *definition* of each filter's semantics (FR-024c) and MAY be used for
  any query that does not feed the tree.
- **FR-024b**: **Paging is by top-level issue, not by row**, per FR-002e. The number of
  rows on a page therefore varies. `bd list` has `--limit` but no offset, which is moot
  now that paging happens in-process — but no `bd`-side limit may be reintroduced that
  would truncate a subtree.
- **FR-024c**: `bd`'s semantics are authoritative for every filter Monocle offers. Where
  `bd`'s behavior differs from a naive local implementation — `--label` is AND while
  `--label-any` is OR, `--title-contains` is case-insensitive, priority 0 is highest —
  Monocle MUST match `bd` and the UI MUST say which semantics apply. Any filter
  implemented in-process MUST be verified against its `bd` flag equivalent.

**Workspace configuration (US5)**

- **FR-013**: The system MUST read its list of workspaces from a JSON configuration
  file stored in the Monocle project directory.
- **FR-014**: Each configured workspace MUST record at least a root directory path and
  a display label; the label MUST default to the directory name when not given.
- **FR-015**: The system MUST let the user add a workspace by supplying a directory
  path (which correctly resolve `~` as HOME dir), and MUST persist the addition to the configuration file.
- **FR-015a**: A submitted path MUST be **canonicalized** before it is validated,
  stored, or compared: expand `~`, resolve to an absolute path, resolve symbolic links,
  and strip trailing separators. The canonical path is the workspace's identity.
- **FR-015b**: The canonical path is **identity, not presentation.** The selector shows
  the workspace's display label (FR-014), so a canonicalization that produces an
  unfamiliar path (macOS rewriting `/var` to `/private/var`) never becomes what the
  user reads. The canonical path MUST remain inspectable.
- **FR-016**: The system MUST validate a submitted path (exists, is a directory,
  contains `.beads/`) and MUST reject invalid paths with a message identifying the
  failed check, leaving the file unchanged.
- **FR-017**: The system MUST NOT create duplicate entries for a path already
  configured. Two submissions are the same workspace when their **canonical paths**
  match (FR-015a) — so `~/projects/thread`, `./thread`, a trailing-slash variant, and a
  symlink to the same directory all resolve to one entry.

**Cross-cutting**

- **FR-025**: **This feature is read-only** — no interaction may create, modify, close,
  or delete a Beads issue. Writes to the workspace configuration file are the only
  permitted mutations.

  This is a **scope boundary for this spec, not an architectural constraint on
  Monocle.** Later specs in this repo will add write capability (the "CRUD activities"
  in Out of Scope), and doing so is an ordinary extension, not a reversal of this
  requirement. Nothing built here may foreclose it: `beads/client.clj` is a general
  invoker, not a read-only one, and the constitution's Principle I already describes a
  write as "a `bd` invocation".
- **FR-026**: All issue-derived text MUST be rendered as text, never as executable or
  structural markup.
- **FR-027**: The system MUST serve only on the local machine and MUST NOT require
  authentication.

### Key Entities

- **Workspace**: A Beads-tracked project. Identified by its **canonical** root directory
  path (FR-015a) — `~` expanded, absolute, symlinks resolved, no trailing separator —
  which is what duplicate detection compares. Carries a display label, which is what the
  user sees, and, derived at read time, whether it is currently reachable. A workspace is
  the scope for every issue id and every list operation.
- **Issue**: One Beads issue as reported by `bd`. See the field inventory below for the
  full set and which of them the list shows.
- **Comment**: A dated, attributed note attached to an issue. Read-only here, and shown
  only in the detail panel.
- **Dependency**: A directed relationship between two issues within a workspace, carrying
  a type (`parent-child`, `blocks`). Used to list an issue's immediate relatives; the
  wider graph is out of scope.
- **Label**: A free-form string tag on an issue; `bd` reports them as a plain array
  (`["panel-fix"]`) and calls them **labels** (`bd label`, `--labels`; `bd tag` is an
  alias that adds one). They are heavily used in practice — `../thread` carries `US1`
  (53 issues), `foundational` (52), `US2` (28), `setup` (28), `feature-006` (13) — which
  is why they earn a place on the list rather than only in the detail.
- **Workspace configuration**: The ordered, user-owned list of known workspaces held in
  a JSON file in the Monocle project directory. It is Monocle's only persistent state
  and contains no issue data.

#### Field inventory — what `bd` actually reports

Measured against `../thread` (869 issues) on 2026-08-13. **`bd` omits empty fields
entirely**, so any one issue carries a subset of these; the union across a workspace is
what follows.

`bd list --json` reports **24 distinct fields**:

| Shown on the list (7 + a date) | Detail-only (16) |
|---|---|
| `id`, `status`, `issue_type`, `priority`, `title`, `assignee`, `labels`, plus **one of** `closed_at` / `started_at` / `created_at` per FR-002b | `description`, `design`, `acceptance_criteria`, `notes`, `parent`, `dependencies`, `dependency_count`, `dependent_count`, `comment_count`, `owner`, `created_by`, `updated_at`, `estimated_minutes`, and whichever two of `closed_at`/`started_at`/`created_at` the row did not display |

**The four date fields, measured across all 869 issues:**

| Field | Populated | Note |
|---|---|---|
| `created_at` | 869 / 869 | always present — the safe fallback |
| `updated_at` | 869 / 869 | always present |
| `closed_at` | 850 / 850 closed | every closed issue has one; zero exceptions |
| `started_at` | 440 total, but **2 still open** | 438 of the 440 are already closed, so `closed_at` wins for them |

`created_by` is an author string (`"mlimotte"`), not a date, and stays a detail field.

Two source commands, and they are not nested:

- **`bd list --json`** — has the three roll-up counts (`comment_count`,
  `dependency_count`, `dependent_count`) and `estimated_minutes`.
- **`bd show <id> --long --json`** — has `dependents` (reverse dependencies), which
  `list` does not report at all, and expands `dependencies`/`dependents` into full
  records carrying a `dependency_type` (`parent-child`, `blocks`). It drops the roll-up
  counts.

Neither is a superset of the other, so the detail view sources what it needs from
both. `--long` is required: plain `bd show --json` omits `acceptance_criteria`,
`labels`, `parent`, `started_at`, `close_reason`, and `closed_at`.

**Known gap in this inventory.** It is measured against one workspace. `bd` also models
**`due_at`** and **`defer_until`** (`bd create --due/--defer`; `bd list --overdue`,
`--deferred`, `--due-before`, `--defer-after`), but **zero** of `../thread`'s 869 issues
populate them, so they never appear in its JSON. A workspace that uses due dates will
report keys this table does not list. See Assumptions for how that is handled here.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: A developer goes from a shell prompt in a Beads project to a visible list
  of that project's issues with one command and no further input, in under 10 seconds
  on a warm start.
- **SC-002**: A workspace of ~900 issues shows its first page of results within 2
  seconds of selection, and a sort or filter action updates the list within 2 seconds.
  Measured baseline on `../thread`: the full-set fetch the tree requires (FR-024a) costs
  ~0.55s and 2.4 MB before parsing, so **every** list interaction pays it. This is the
  budget to watch: fetch + parse + tree assembly + render must stay comfortably inside
  2s, and the busy indicator (FR-005b) is now load-bearing rather than rare.
- **SC-003**: Switching between two configured workspaces takes exactly one interaction
  (open dropdown, pick) and completes without a full application restart.
- **SC-004**: Registering a new workspace takes under 30 seconds and never requires the
  user to open a text editor.
- **SC-005**: 100% of `bd` invocation failures — non-zero exit, unparseable output, and
  timeout — surface to the user as a message identifying what failed; zero failures
  present as an empty list, and no failure leaves the UI stuck.
- **SC-006**: No issue is hidden without saying so: for at least three workspaces of
  differing size, every id in the workspace is either displayed or excluded by a filter
  the user can see and clear — reconciled against `bd list --all`.
- **SC-007**: An issue changed outside Monocle is reflected on the next request, with
  no action needed beyond viewing the list.
- **SC-008**: A developer reads five issues in succession at **one interaction each** —
  by mouse or by keyboard alone — never losing the list, its scroll position, or its
  filters.
- **SC-009**: Every field `bd` reports for an issue is visible somewhere in the detail
  panel — verified field-by-field against the inventory under Key Entities, using at
  least three issues with differing field populations (one closed, one with a parent
  and dependencies, one with neither).

## Assumptions

- **Single local user.** Monocle runs on the developer's own machine, bound to
  localhost, with no authentication, no multi-user concerns, and full trust in the
  filesystem paths the user configures.
- **`bd` is the sole gateway to issue data**, invoked per request in the workspace
  directory. Monocle holds no database and no issue cache — required by Principle I of
  the project constitution, and the reason SC-007 is achievable at all.
- **Config file location**: `local/monocle.json` under the Monocle project directory.
  `local/` is already git-ignored, which matches the user's "a local (in this dir)
  config file" and keeps machine-specific paths out of version control.
- **Default issue set** matches `bd list`'s own default (open issues, excluding closed),
  with closed issues reachable through the US4 status filter. In `../thread` this is the
  difference between 20 rows and 869.
- **Default columns** are id, status, type, priority, title, assignee, labels, and the
  status-aware date — chosen to fit a laptop screen without horizontal scrolling. Every
  other field is reachable through the US3 detail panel. These are Monocle's choice, not
  `bd list`'s (FR-003); the column set is expected to be revised once the grid is in
  real use.
- **`updated_at` is not a default column.** It was, and the measurement removed it: for
  **835 of 850** closed issues (98%) `updated_at` is within a minute of `closed_at`,
  because closing *is* the last update. It stays informative only for open issues — 10
  of 19 in `../thread` — which does not earn a column's width against 869 rows. It
  remains a sort key (FR-021, delegable to `bd list --sort updated`) and a detail field.
- **`due_at` / `defer_until` are out of the default column** for now, because no
  workspace on hand populates them. This is the weakest assumption in the spec: a due
  date — especially an overdue one — outranks any lifecycle date for urgency, so a
  workspace that adopts them will want the date column to prefer them. Revisit when one
  does; the FR-002b table is where that branch would go.
- **Long-form text is displayed as plain text with its line breaks preserved**, not
  rendered as Markdown. Beads descriptions contain heading syntax, indented code, and
  ASCII tables; interpreting them as Markdown would reflow content the author aligned
  by hand. Rendering Markdown is a later decision, not an assumption to bake in now.
- **The system default browser**, opened via the platform's own "open this URL"
  mechanism. The original request named Chrome; the author revised this to the default
  browser, which removes a hard dependency and a per-platform Chrome-locating problem.
  Printing the URL is the fallback when no browser can be opened.
- **Page size**: large workspaces are paginated rather than rendered in full; 40
  **top-level issues** per page is the starting point (FR-024b), so the row count per
  page varies with how many descendants those issues have. In `../thread` the average
  top-level issue has ~1.8 descendants and the largest has 16.
- **Sort within the tree is the simple model, chosen deliberately.** Sorting reorders
  top-level issues only; a child never sorts away from its parent. The richer
  alternative — sorting all issues flat and showing hierarchy only when the order
  happens to permit it — is not attempted in this pass. Revisit if the simple model
  proves limiting in use.
- **Filtering keeps ancestors as context** rather than flattening the tree or hiding
  matches (FR-002f). It costs nothing extra because the full set is already loaded, and
  it is what makes a label filter useful: `--label US1` matches 53 issues in `../thread`
  scattered across the tree, and seeing them without their parents would lose the
  structure that makes them interpretable.
- **The `thread` project's grid component is a starting point, not a dependency.** It is
  a column-spec-driven grid whose read-only rendering, sorting, and paging are reusable;
  its editing machinery is bound to that project's database and is out of scope here.

## Out of Scope

Explicitly **not** part of this feature — each is a candidate for a later spec:

- Creating, editing, closing, deleting, or commenting on issues (the "CRUD activities"
  from the project description).
- Markdown or rich-text rendering of issue long-form fields (see Assumptions).
- Dependency graphs, epic/parent-child tree rendering, and swarm views. US3 lists an
  issue's immediate relatives; it does not visualize the graph.
- Removing or reordering workspaces in the configuration (adding is in scope; managing
  is not).
- Any synchronization, federation, import/export, or git operation against a workspace.
- Remote or multi-user access, authentication, and deployment beyond the local machine.
