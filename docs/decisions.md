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
