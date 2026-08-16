# Monocle

A viewer for [Beads](https://github.com/steveyegge/beads) issues.

A small server-rendered Clojure web app: http-kit + reitit + hiccup + Datastar, wired
together with Integrant. No database — issue data comes from `bd`.

## Run it

```bash
clj -M:dev
```

then in the REPL:

```clojure
(go)      ; → http://localhost:7410
(reset)   ; reload changed namespaces and restart
(halt)
```

## Configure

`local/monocle.json` (git ignored) is your config file: the workspaces the selector
offers, plus settings. It is re-read on every request, so an edit shows up on the next
page load — no restart. Adding a workspace through the UI rewrites only `workspaces`;
everything else in the file is left alone.

```json
{
  "version": 1,
  "theme": "dark",
  "workspaces": [
    { "path": "~/projects/monocle", "label": "monocle" }
  ],
  "pinnedLabels": [
    { "name": "polish", "color": "#f5c542" },
    { "name": "agent-candidate", "color": "#6f42c1" },
    "needs-triage"
  ]
}
```

`theme` is `"light"` (the default), `"dark"`, or `"system"` to follow the OS setting
(`"auto"` works too). Anything else falls back to light. Like every other setting here it
takes effect on the next page load — reload the tab, no restart.

`pinnedLabels` are the labels your workflows actually turn on: they lead every label
chooser (the panel's quick-add, the list's label filter) and get their own pill. An
entry is a name, or a name with a `color`. **`color` is hex only** (`#rgb`, `#rrggbb`,
`#rrggbbaa`) — it is rendered into a `style` attribute, so nothing that could carry a
`;` is accepted; a rejected color costs the pill its color, not the label its place. The
text color is computed from the background, never configured.

Ports, timeouts, and the path of the config file itself come from `local/env.edn`, then
env vars, then JVM system properties — later wins. See
`src/mlimotte/monocle/config.clj` for every key and its default.

## Test

```bash
clojure -M:test               # excludes ^:integration
clojure -M:test-integration   # only ^:integration
```

## Layout

```
src/mlimotte/monocle/
  system.clj        Integrant graph + logging setup (the composition root)
  config.clj        Ports, paths, env
  server.clj        http-kit + reitit routes (:http/server component)
  web/views.clj     Page shell + pages (hiccup)
  web/labels.clj    Pinned labels: pill color, ordering, grouped chooser options
  web/datastar.clj  Datastar <-> Ring transport
  web/assets.clj    Content-versioned asset URLs, pinned Datastar bundle
  web/kvstore.clj   Ephemeral server-owned UI state
dev/user.clj        REPL entry point: (go) / (reset) / (halt)
resources/public/   css/tokens.css (design tokens), css/app.css (components)
docs/               ui-conventions.md, decisions.md
```

Working on this project? Read `CLAUDE.md` and `docs/ui-conventions.md` first.
