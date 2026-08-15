# Quickstart — working on 002

## Run it

```bash
clj -M:dev
```

```clojure
(go)      ; → http://localhost:7410
(reset)   ; reload changed namespaces and restart
(halt)
```

**Route-shape changes need `(reset)`.** This feature adds five routes, so the first
`(reset)` after touching `server.clj` is mandatory — handler *bodies* hot-reload
through var refs, route *shapes* do not.

## Test

```bash
clojure -M:test                                     # the suite, excludes ^:integration
clojure -M:test -n mlimotte.monocle.web.editors-test # one namespace
clojure -M:test-integration                         # ONLY ^:integration
```

Never `clojure -M:test -i :integration` — extra args append to the alias's
`:main-opts` and the runner ANDs inclusion with exclusion, silently selecting zero
tests.

## Testing writes without touching a real tracker

Write tests **must not** run against the repo's own beads database. Use a throwaway
workspace, which is what every measurement in `research.md` used:

```bash
d=$(mktemp -d) && cd "$d" && git init -q . && bd init --prefix tst
id=$(bd create "seed issue" --silent | tail -1)
# … exercise writes against $id …
bd dolt stop && cd - && rm -rf "$d"
```

`bd dolt stop` before removing the directory — `bd init` starts a Dolt server for that
workspace and it outlives the shell otherwise.

Mark anything that shells out to a real `bd` as `^:integration`. Editor *rendering*
needs no `bd` at all — that is why `web/editors.clj` knows nothing about it.

## Where things live

| Question | File |
|---|---|
| How is a signal named for issue X field Y? | `web/editors.clj` |
| What HTML does an editor produce? | `web/editors.clj` |
| What happens when a commit arrives? | `web/writes.clj` |
| What argv does a write build? | `beads/client.clj` |
| Which fields are editable at all? | `data-model.md` §1 |
| Why is `closed` missing from the status dropdown? | `contracts/bd-cli.md` — it records no reason |
| Why is owner read-only? | `contracts/bd-cli.md` — there is no `--owner` flag |
| Why is the notice outside the panel? | `contracts/http-routes.md` — the close destroys the panel |

## The three gotchas most likely to bite

1. **A fragment with no id silently no-ops.** Datastar morphs by
   `getElementById`. If an editor "does nothing", check the id before anything else.
2. **`data-signals__ifmissing`, never plain `data-signals`,** for pending/baseline
   signals. Plain `data-signals` resets the user's edit on every fragment that carries
   it — and it will look like the edit "randomly" reverts.
3. **v1.0 colon syntax**: `data-on:click`, `data-attr:disabled`. The RC-era dash forms
   (`data-on-click`) fail **silently**.

## Before you commit

- New CSS value → token in `tokens.css` first, then a rule in `app.css` scoped to a
  class hook. No literals, no inline `style=""`.
- New namespace → docstring. Changed a namespace's job → update its docstring in the
  same change.
- New JS glue item → it is a design decision, needs a `docs/decisions.md` entry, and
  must be enumerated in the glue file header. This feature is allotted exactly **one**
  (the `beforeunload` dirty guard).
- An interaction that does not classify onto `docs/ui-conventions.md` → extend that doc
  **first**.

## Verifying a change by hand

```bash
bd show <id> --long --json | jq '{title, status, close_reason, labels}'
```

`--long` is mandatory: without it `bd` omits `labels`, `acceptance_criteria`, `parent`,
`started_at`, `close_reason`, and `closed_at`, and you will conclude a write failed
when it did not.
