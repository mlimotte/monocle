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
  web/datastar.clj  Datastar <-> Ring transport
  web/assets.clj    Content-versioned asset URLs, pinned Datastar bundle
  web/kvstore.clj   Ephemeral server-owned UI state
dev/user.clj        REPL entry point: (go) / (reset) / (halt)
resources/public/   css/tokens.css (design tokens), css/app.css (components)
docs/               ui-conventions.md, decisions.md
```

Working on this project? Read `CLAUDE.md` and `docs/ui-conventions.md` first.
