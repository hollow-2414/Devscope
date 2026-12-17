---
description: Universal rules for every DevScope implementation stage. Applies to all agents and contributors in this repository.
---

# DevScope Project Rules (Universal Stage Rules)

These rules are mandatory for **every stage** of this project. No stage or task may bypass them.

## Mandatory Stage Rules

1. **Read both foundational Markdown documents before starting:**
   - [DevScope_Production_Grade_Product_Blueprint.md](DevScope_Production_Grade_Product_Blueprint.md)
   - [DevScope_Production_Engineering_Coding_Manual.md](DevScope_Production_Engineering_Coding_Manual.md)
2. **Inspect the existing code before modifying it:**
   - Review the current repository structure, POMs, existing classes, tests, and `docs/` before making any edits.
3. **Implement only the stage explicitly authorized by the user:**
   - Do not build future-stage modules, features, or integrations ahead of authorization.
4. **Never silently decide unresolved items:**
   - Where the manual or blueprint marks a decision unresolved (e.g., Section 25 open decisions, unpinned dependency versions, missing design choices), record and report it in [docs/unresolved-decisions.md](docs/unresolved-decisions.md) for review rather than guessing or hardcoding an assumption.
5. **Every meaningful component needs tests:**
   - Add unit, boundary, and/or negative tests covering normal paths, failure paths, and module isolation rules.
6. **Every stage must finish with a build and verification report:**
   - Run the full build and test suite (`mvn -o clean verify` when offline, or `mvn clean verify`), and report every file created/modified, every dependency added, every architectural decision made, exact test/build results, and every unresolved issue.
7. **No GitHub for now:**
   - Do not create, initialize remotes for, or connect any GitHub repository unless explicitly authorized.
8. **No paid APIs, cloud processing, or mandatory external services:**
   - Keep the product local-first, free, and offline-capable at runtime, with zero mandatory external network dependencies.
9. **No unnecessary dependencies or infrastructure:**
   - Strictly enforce module dependency boundaries (`devscope-api`, `devscope-core`, and `devscope-evidence` must never depend on Spring Boot, OpenTelemetry SDK, Kafka, Redis, databases, or CLI). Do not add Docker, external databases, brokers, or helper libraries without clear justification.
10. **Never move to the next stage without reviewing the previous one:**
    - Stop at the end of every authorized stage, present the Stage verification report and unresolved items, and wait for explicit user review and approval before starting the next stage.

## Current architecture source of truth

For architecture questions, use [ADR-002](docs/adr/ADR-002-constrained-hybrid-runtime-architecture.md) together with the actual module boundaries and tests. The current supported direction is an in-process, local-first Spring Boot integration with bounded asynchronous capture and one canonical evidence-admission path. OpenTelemetry/OTLP is optional interoperability work, not a required runtime dependency or the primary capture path. Do not introduce a daemon, sidecar, universal Java agent, network receiver or public plugin API without explicit authorization.
