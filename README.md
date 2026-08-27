# Monocle

A web UI for [Beads](https://github.com/gastownhall/beads) — the issue tracker your
coding agents use to coordinate with each other and with you.

Browse, search, and filter issues as a tree; open one to read it; edit fields and
labels in place. Server-rendered Clojure (http-kit + reitit + hiccup + Datastar,
wired with Integrant). **No database** — every read and write shells out to the `bd`
CLI, so Monocle is a view onto the tracker your agents are already writing to, not a
copy of it.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/img/monocle-dark.jpg">
  <img alt="Monocle's issue list: a tree of beads with the detail panel open beside it"
       src="docs/img/monocle-light.jpg">
</picture>

*The issue list, with the detail panel open. Monocle viewing its own tracker —
the epic in the screenshot is the one that produced this README.*

> **Status: early, and built for one person's workflow.** It works, it has tests, and
> it is what I use daily — but it moves fast, makes no compatibility promises, and is
> pinned to a particular `bd` version's output. Expect to read some source. Issues and
> PRs are welcome.

## Requirements

| | |
|---|---|
| [`bd`](https://github.com/gastownhall/beads) | **1.2.2 or newer.** 1.0.3 will not work: 1.2.2 made comment inlining opt-in, and Monocle passes the `--include-comments` flag that only it accepts. `brew install beads` |
| [Clojure CLI](https://clojure.org/guides/install_clojure) | 1.12+ |
| A JDK | 21+ |

You also need at least one Beads workspace — a directory with a `.beads/` in it.

## Run it

```bash
git clone https://github.com/mlimotte/monocle.git
cd /any/project/with/a/.beads/dir
/path/to/monocle/bin/monocle
```

`bin/monocle` starts the server if one isn't already up and **prints the URL** (it
does not seize your browser; pass `--open` if you want it to). The directory you run
it from becomes the workspace — so running it inside a project points at that
project, even when the server was started from somewhere else.

Putting `monocle` on your `PATH` (a symlink to `bin/monocle`) is the intended way to
use it.

For development, use the REPL instead:

```bash
clj -M:dev
```

```clojure
(go)      ; → http://localhost:7410
(reset)   ; reload changed namespaces and restart
(halt)
```

## What's there

- **`/`** — the issue list: a tree of top-level issues with their descendants, with
  sorting, filtering (status, type, priority, label, assignee, text), and paging.
  Click a row to open the detail panel beside it.
- **`/issue/:id`** — the same detail renderer as a standalone, linkable page.
- **`/activity`** — a feed of recent workspace activity, read from
  `.beads/interactions.jsonl`.
- A workspace selector in the top nav, so several projects' trackers are one click
  apart.

## ⚠️ It writes to your tracker

Monocle is not read-only. It can **edit fields, add and remove labels, add comments,
create issues, and close them** — by invoking `bd`, against the real database. There
is no undo beyond what `bd` itself offers.

It also serves **no authentication of any kind**. That is why it binds `127.0.0.1` by
default. Do not move it to `0.0.0.0` and do not put it on a shared host; anyone who
can reach the port can rewrite your issue tracker.

## Configure

### `local/monocle.json` — your settings

Git-ignored, hand-edited, and **re-read on every request**, so an edit shows up on the
next page load — no restart. Adding a workspace through the UI rewrites only the
`workspaces` key; everything else in the file is left alone.

```json
{
  "version": 1,
  "theme": "dark",
  "workspaces": [
    { "path": "~/projects/monocle", "label": "monocle" },
    { "path": "~/projects/other",   "label": "other" }
  ],
  "pinnedLabels": [
    { "name": "polish", "color": "#f5c542" },
    { "name": "needs-triage", "color": "#6f42c1" },
    "on-deck"
  ],
  "hiddenFields": ["Estimate", "Owner"]
}
```

**`workspaces`** — the projects the selector offers. A `path` may use `~`; it is
canonicalized (absolute, symlinks resolved) to identify the workspace. `label` is
presentation only. A missing file is not an error: the launch directory becomes the
sole workspace.

**`theme`** — `"light"` (the default), `"dark"`, or `"system"` to follow the OS
setting (`"auto"` works too). Anything else falls back to light.

**`pinnedLabels`** — the labels your workflow actually turns on. They lead every label
chooser in their own group and get their own colored pill. An entry is a bare name, or
a name with a `color`. **`color` is hex only** (`#rgb`, `#rrggbb`, `#rrggbbaa`) — it is
rendered into a `style` attribute, so nothing that could carry a `;` is accepted. A
rejected color costs the pill its color, not the label its place. The text color is
computed from the background, never configured.

**`hiddenFields`** — detail-panel rows to omit. Presentation only: a hidden field keeps
its editor route and its write path. The vocabulary is closed, and an unrecognized name
is skipped rather than thrown on, so a typo costs you that one entry. Names are matched
case- and punctuation-insensitively, so `"Close reason"`, `"close_reason"` and
`"Close-Reason"` are the same name:

`title` · `labels` · `status` · `type` · `priority` · `assignee` · `estimate`
(`estimated-minutes`) · `description` · `design` · `acceptance`
(`acceptance-criteria`) · `notes` · `owner` · `created-by` · `created`
(`created-at`) · `updated` (`updated-at`) · `started` (`started-at`) · `closed`
(`closed-at`) · `close-reason` · `comments` · `dependencies` · `dependents` ·
`parent`

### Ports, paths, and timeouts

These come from `local/env.edn` (optional, git-ignored), then environment variables,
then JVM system properties — **later wins**. All defined in
[`src/mlimotte/monocle/config.clj`](src/mlimotte/monocle/config.clj), and nothing else
in the codebase hardcodes one.

| Environment variable | `env.edn` key | Default | |
|---|---|---|---|
| `MONOCLE_SERVER_PORT` | `:monocle-server-port` | `7410` | |
| `MONOCLE_SERVER_IP` | `:monocle-server-ip` | `127.0.0.1` | Bind address. See the warning above before changing this. |
| `MONOCLE_CONFIG_FILE` | `:monocle-config-file` | `local/monocle.json` | Path of the settings file above. |
| `MONOCLE_DEFAULT_WORKSPACE` | `:monocle-default-workspace` | the launch directory | Workspace used before any selection is made. |
| `MONOCLE_BD_BIN` | `:monocle-bd-bin` | `bd` | The `bd` executable to invoke. |
| `MONOCLE_BD_TIMEOUT_MS` | `:monocle-bd-timeout-ms` | `10000` | Hard timeout per `bd` call — a hang detector, not a performance budget. |
| `MONOCLE_PAGE_SIZE` | `:monocle-page-size` | `40` | Top-level issues per page (not rows — descendants ride along). |
| `MONOCLE_ACTIVITY_LIMIT` | `:monocle-activity-limit` | `100` | Entries `/activity` shows before it says it capped. `?n=` overrides, `?n=all` removes it. |
| `MONOCLE_MAX_FIELD_BYTES` | `:monocle-max-field-bytes` | `65535` | Ceiling for a long-form field, in UTF-8 bytes — the width of Dolt's TEXT column. |

`env.edn` is a plain EDN map:

```clojure
{:monocle-server-port 7411
 :monocle-page-size   60}
```

## Test

```bash
clojure -M:test               # the whole suite (excludes ^:integration)
clojure -M:test-integration   # ONLY ^:integration — shells out to a real bd
```

## Layout

```
bin/monocle              launcher: start the server if needed, print the URL
src/mlimotte/monocle/
  main.clj               production entry point (bin/monocle)
  system.clj             Integrant graph + logging (the composition root)
  config.clj             every port, path, and timeout
  server.clj             http-kit + reitit route table (:http/server)
  workspace.clj          the config file and workspace identity rules
  beads/
    client.clj           the `bd` process boundary (babashka.process, timeout)
    issue.clj            the ONLY parser of bd's JSON
    tree.clj             flat bd list → parent/child tree
    query.clj            filter, sort, and page the tree
    activity.clj         .beads/interactions.jsonl → the activity log
  web/
    views.clj            page shell + pages (hiccup)
    grid.clj             column-spec-driven read-only grid
    issue_panel.clj      one issue's full detail (panel and standalone page)
    editors.clj          click-to-edit rendering: signals, field states
    writes.clj           the write handlers: field commit, close, create, label
    labels.clj           pinned labels: pill color, ordering, chooser groups
    activity.clj         /activity — the feed page
    nav.clj              top nav: workspace selector, freshness, bd version
    theme.clj            config `theme` → the one data-theme attribute
    datastar.clj         Datastar <-> Ring transport, both directions
    assets.clj           content-versioned asset URLs, pinned Datastar bundle
    kvstore.clj          ephemeral server-owned UI state (TTL KV)
dev/user.clj             REPL entry point: (go) / (reset) / (halt)
resources/public/        css/tokens.css (design tokens), css/app.css (components)
docs/                    ui-conventions.md, decisions.md
specs/                   the specs the features were built from
```

## Contributing

PRs welcome. Two things to read first:

- **[`docs/ui-conventions.md`](docs/ui-conventions.md)** — the UI decision ladder
  (server round-trip → native HTML → CSS → Datastar attributes → JS glue, in that
  order, stopping at the first rung that works), the state-ownership rules, and the
  JS glue budget. Any change under `src/mlimotte/monocle/web/` or
  `resources/public/` is in its scope.
- **[`docs/decisions.md`](docs/decisions.md)** — append-only, dated. Why something is
  the way it is, and what was tried and rejected. Check it before "cleaning up"
  something that looks odd; it may be load-bearing.

Design values are tokens: `resources/public/css/tokens.css` holds every color,
spacing, and size, and `app.css` contains no literals. Add the token first.

## Credits

**[Beads](https://github.com/gastownhall/beads)** is by
**[Steve Yegge](https://yegge.ai/)** — thank you for building a tracker that agents
and humans can share. Monocle is only a window onto it; the hard part is his.
([bibliography](https://yegge.ai/bibliography) ·
[Medium](https://steve-yegge.medium.com/))

Built with [Claude Code](https://claude.com/claude-code) — including this README.

## License

[MIT](LICENSE)
