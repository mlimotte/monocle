# Implementation Plan: [FEATURE]

**Branch**: `[###-feature-name]` | **Date**: [DATE] | **Spec**: [link]
**Input**: Feature specification from `/specs/[###-feature-name]/spec.md`

**Note**: This template is filled in by the `/speckit.plan` command. See `.specify/templates/plan-template.md` for the execution workflow.

## Summary

[Extract from feature spec: primary requirement + technical approach from research]

## Technical Context

<!--
  ACTION REQUIRED: Replace the content in this section with the technical details
  for the project. The structure here is presented in advisory capacity to guide
  the iteration process.
-->

**Language/Version**: [e.g., Python 3.11, Swift 5.9, Rust 1.75 or NEEDS CLARIFICATION]  
**Primary Dependencies**: [e.g., FastAPI, UIKit, LLVM or NEEDS CLARIFICATION]  
**Storage**: [if applicable, e.g., PostgreSQL, CoreData, files or N/A]  
**Testing**: [e.g., pytest, XCTest, cargo test or NEEDS CLARIFICATION]  
**Target Platform**: [e.g., Linux server, iOS 15+, WASM or NEEDS CLARIFICATION]
**Project Type**: [e.g., library/cli/web-service/mobile-app/compiler/desktop-app or NEEDS CLARIFICATION]  
**Performance Goals**: [domain-specific, e.g., 1000 req/s, 10k lines/sec, 60 fps or NEEDS CLARIFICATION]  
**Constraints**: [domain-specific, e.g., <200ms p95, <100MB memory, offline-capable or NEEDS CLARIFICATION]  
**Scale/Scope**: [domain-specific, e.g., 10k users, 1M LOC, 50 screens or NEEDS CLARIFICATION]

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

Answer each gate explicitly. A "no" is a violation and MUST be recorded in
Complexity Tracking below with the simpler alternative and why it was rejected.
See `.specify/memory/constitution.md` for the full text.

| # | Gate | Pass? |
|---|------|-------|
| I | All durable data flows through `bd`; no database, no on-disk/in-memory cache of issue data. `bd` parsing lives in one namespace per concern; non-zero exits surface as visible errors. | |
| II | New components are declared in `system/load-config` with matching `init-key`; no hidden singletons; every new path/port/env value lives in `config`; every new namespace has a docstring. | |
| III | Each interaction was tried against the decision ladder in order (round-trip → native HTML → CSS → Datastar attrs → glue), stopping at the first rung that works. No business logic or data derivation on the client. Any new JS glue item is enumerated and justified in the glue file header. | |
| IV | Every piece of state is placed by the ownership table. No client-only application state; no signal count that grows with the data; signal names are generated server-side only. | |
| V | Fragments carry stable ids and reuse the page's renderer; view state lives outside the morph target; no `data-signals` for pending/baseline signals on a fragment; reads are GET+html, element+signal writes are SSE; no `contentType: 'form'`. | |
| VI | Everything interpolated into a Datastar expression is URL-encoded, a server-computed literal, or a signal reference. Signal seeds go through cheshire. | |
| VII | No new literal in `app.css` (token first); component rules scoped to a class hook; no inline `style=""` except genuinely dynamic values. | |
| VIII | Choices that foreclose an alternative get a dated `docs/decisions.md` entry; interactions that don't classify onto `docs/ui-conventions.md` extend that doc first. | |

## Project Structure

### Documentation (this feature)

```text
specs/[###-feature]/
├── plan.md              # This file (/speckit.plan command output)
├── research.md          # Phase 0 output (/speckit.plan command)
├── data-model.md        # Phase 1 output (/speckit.plan command)
├── quickstart.md        # Phase 1 output (/speckit.plan command)
├── contracts/           # Phase 1 output (/speckit.plan command)
└── tasks.md             # Phase 2 output (/speckit.tasks command - NOT created by /speckit.plan)
```

### Source Code (repository root)
<!--
  ACTION REQUIRED: mark which of these files this feature touches, and add the
  new namespaces it introduces. Monocle is one process with one composition
  root — a feature does NOT get its own top-level directory.
-->

```text
src/mlimotte/monocle/
├── system.clj        Integrant graph (load-config) + init-key/halt-key! — new components go here
├── config.clj        every path/port/env value
├── server.clj        http-kit + reitit routes
└── web/
    ├── views.clj     page shell + server-rendered pages (hiccup)
    ├── datastar.clj  Datastar <-> Ring transport
    ├── assets.clj    content-versioned asset URLs, pinned Datastar bundle
    └── kvstore.clj   ephemeral server-owned UI state (:ui/state-store)

resources/public/
├── css/tokens.css    design tokens — new values start here
├── css/app.css       component styles, no literals
└── js/               at most ONE glue file, items enumerated in its header

test/mlimotte/monocle/   mirrors src/; ^:integration for tests needing a real `bd`
dev/user.clj             REPL entry: (go) / (reset) / (halt)
docs/                    ui-conventions.md (maintained), decisions.md (append-only)
```

**Structure Decision**: [Document the selected structure and reference the real
directories captured above]

## Complexity Tracking

> **Fill ONLY if Constitution Check has violations that must be justified**

| Violation | Why Needed | Simpler Alternative Rejected Because |
|-----------|------------|-------------------------------------|
| [e.g., 4th project] | [current need] | [why 3 projects insufficient] |
| [e.g., Repository pattern] | [specific problem] | [why direct DB access insufficient] |
