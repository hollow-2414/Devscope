# ADR-001: Initial Delivery Architecture (Stage 0 Baseline)

**Status:** Accepted baseline direction (per Manual Section 2)
**Date:** 2026-12-09

> This ADR records the Stage 0 module-boundary baseline. The current runtime topology and source-admission decision is recorded in [ADR-002](ADR-002-constrained-hybrid-runtime-architecture.md).

## Context

DevScope aims to provide local-first runtime correctness evaluation and evidence-backed localization for Java / Spring Boot applications without requiring cloud accounts, paid APIs, Docker, or replacing existing trace viewers.

## Decision

1. Structure the project as a Maven multi-module build with strict dependency boundaries:
   - `devscope-bom` aligns module versions and the pinned Spring Boot `3.4.1` baseline.
   - `devscope-api`, `devscope-core`, and `devscope-evidence` remain strictly free of Spring Boot, OpenTelemetry SDK, database, messaging, storage, and CLI dependencies.
2. Follow the phased implementation gates in Section 23 of `DevScope_Production_Engineering_Coding_Manual.md`:
   - Only `devscope-bom`, `devscope-api`, `devscope-core`, and `devscope-evidence` are initialized in Stage 0.
   - Later modules (`devscope-invariants`, `devscope-diagnostics`, `devscope-storage`, `devscope-otlp`, `devscope-engine`, `devscope-cli`, `devscope-spring-boot-autoconfigure`, `devscope-spring-boot-starter`, `devscope-testkit`, `devscope-integration-tests`) are deferred until their respective phase gates.

## Consequences

- Core contracts can be compiled, tested, and verified completely offline with zero external infrastructure.
- Module boundary tests in each initial module can enforce dependency isolation before domain or runtime code is added.

## Revisit Conditions

- Any proposal to introduce a framework dependency into `devscope-api`, `devscope-core`, or `devscope-evidence`.
- Changes to the pinned Java 21 or Spring Boot `3.4.1` baseline.
