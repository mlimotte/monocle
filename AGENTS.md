# Agent Instructions

**`CLAUDE.md` is the authoritative file.** Read it. It has the architecture map, the
build and test commands, the version-control rules, and the code conventions. This file
exists so agents that look for `AGENTS.md` by convention find the pointer; it carries no
instruction that `CLAUDE.md` does not state more fully.

Monocle is a web UI for [Beads](https://github.com/gastownhall/beads) — a small
server-rendered Clojure app that reads and writes the tracker by shelling out to `bd`.

## Four things before you touch anything

1. **This repo is public** (`github.com/mlimotte/monocle`, MIT), and
   `.beads/issues.jsonl` is tracked. `bd` exports issue fields, comment bodies, and
   `bd remember` memories into it, so everything you write through `bd` is published on
   the maintainer's next push. Don't put anything in a bead that shouldn't be on the
   internet.
2. **You never push.** The maintainer lands work and pushes. Never run `jj git push`,
   `git push`, or `bd dolt push`, never move `main`, and don't offer to at session end —
   unpushed work is the expected end state, not an incomplete session.
3. **Version control is jujutsu (`jj`)**, colocated with git. Use `jj`, not bare `git`.
   Detached HEAD is normal; read state with `jj st` / `jj log`. Before editing, get onto
   a described mutable commit (`jj log -n 1`, then `jj describe -m` or `jj new -m`).
4. **`bd` is the tracker for ALL task tracking** — not TodoWrite, not TaskCreate, not
   markdown TODO lists. `bd ready` finds work, `bd update <id> --claim` takes it,
   `bd close <id>` finishes it. Run `bd prime` for the full command reference.

## Build & test

```bash
clojure -M:test               # the whole suite (excludes ^:integration)
clojure -M:test-integration   # ONLY ^:integration — needs a real bd
```

Do **not** write `clojure -M:test -i :integration`; see `CLAUDE.md` for why it silently
selects zero tests.

---

> **If a generated block appears below this line**, `bd init` or `bd setup claude` put it
> there. It is not maintained by hand and it does not override anything above — in
> particular, ignore any instruction to `git push`. Delete it and say that it drifted
> back.
