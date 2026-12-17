# ADR-002: Constrained Hybrid Runtime Architecture

**Status:** Accepted current direction
**Date:** 2026-12-10
**Supersedes:** conflicting *proposed* topology statements in the foundational manual and blueprint. ADR-001 remains the accepted Stage 0 module-boundary baseline.

## Decision

DevScope is delivered as a local-first, in-process Java/Spring runtime integration with a technology-independent canonical evidence model and a single bounded admission path.

- The Spring Boot starter is the first supported runtime entry point. It owns opt-in HTTP, method, transaction, async, JDBC and Spring Kafka capture integrations.
- Every source normalizes observations into the canonical evidence model, applies the same privacy, provenance and completeness rules, and delegates canonical validation plus bounded fail-open admission to the existing asynchronous collector.
- `devscope-api`, `devscope-core` and `devscope-evidence` remain independent of Spring, OpenTelemetry SDKs, Kafka, JDBC, databases, storage and CLI dependencies.
- Persisted evidence, replay, invariant evaluation and deterministic diagnostic projection remain DevScope-owned capabilities.
- OpenTelemetry and OTLP are optional interoperability inputs for a later integration. They are not a required runtime dependency, the primary capture path, or a prerequisite for local investigation.
- A local daemon, sidecar, universal Java agent, network receiver and public plugin ecosystem are out of scope for the current direction.

## Capability status

| Capability | Status | Boundary or limitation |
|---|---|---|
| Canonical evidence model, schema validation and privacy processing | Implemented and verified | Owned by `devscope-api`, `devscope-core` and `devscope-evidence`. |
| `DevScopeClient` / `DefaultDevScopeClient` admission path | Implemented and verified | Public application entry point. The internal admission helper is not a public ingestion API. |
| Spring, JDBC and Spring Kafka adapters | Implemented and verified as opt-in adapters | Version- and boundary-limited. They do not define correctness semantics or the canonical model. |
| Provenance, relationships and completeness/loss metadata | Implemented and verified with bounded scope | Provenance and service identity are separate fields. Core loss counters and `EvidenceCompleteness` are bundle-wide; source markers are explicit where known but do not, by themselves, prove that loss is disjoint from an invariant target. Scope-aware invariant evaluation therefore remains conservative (`INCONCLUSIVE` for unknown or potentially relevant loss). The current shared `DefaultDevScopeClient` path uses its established explicit-API provenance for native adapter events rather than inventing adapter-specific labels. |
| Local storage, recovery, replay and bundle catalog | Implemented and verified | Uses the existing `.dse` format and configured durability boundary. |
| Invariant engine, projection and deterministic report | Implemented and verified | Explicit registrations and replayed evidence only; no unsupported root-cause inference. |
| OpenTelemetry/OTLP mapping | Architecturally approved as optional interoperability, not implemented | Any future mapping must validate into the canonical model. OTLP is a protocol, not the internal evidence contract. |
| Scoped completeness beyond current bundle-level accounting | Deferred / known limitation | Rich per-trace, per-transaction and per-adapter loss accounting is not currently represented. |
| Daemon, sidecar, universal agent, public plugin API and complete cross-bundle investigation | Deferred or out of scope | Requires separate product authorization. |

## Canonical admission boundary

The internal `CanonicalEvidenceAdmission` boundary is the controlled handoff for independent observations in the current Spring module. It accepts source-supplied observations, constructs immutable canonical events, applies redaction/tokenization, records explicit incompleteness, preserves supplied provenance, and delegates to the existing bounded collector. It is verified by the in-memory fixture and is not a public source-ingestion API. The helper has no Spring, JDBC, Kafka, OpenTelemetry or transport dependency.

The collector remains responsible for bounded queue admission, canonical-event validation, batching, persistence handoff, bundle-wide loss accounting and lifecycle notifications. Storage separately validates bundle/record persistence integrity and recovery; it is not an alternate canonical admission pipeline. Admission does not imply persistence or durability. Correlation identifiers do not establish causality, and uncertain duplicates remain evidence with ambiguity rather than being globally deduplicated.

## Consequences

- The verified in-memory fixture demonstrates that a second observation source can use the same internal admission path without changing invariant evaluation, diagnostic projection, replay or the segment format. This is not a public plugin or source-independent ingestion guarantee; any future production source still requires adapter-specific integration and verification.
- The first implementation remains easy to run offline and keeps application overhead bounded and fail-open.
- Source-specific integrations may report only the provenance they can establish. Missing or dropped evidence remains visible through existing completeness metadata.
- Cross-process correlation, OTLP transport selection, production-safe defaults, universal driver compatibility and daemon lifecycle remain separate decisions.

## Validation

The canonical admission boundary is covered by an in-memory independent-source fixture. Tests verify shared admission, distinct provenance, privacy enforcement, ambiguous-duplicate preservation, bounded rejection and replay compatibility. The full native JDK 21 Maven reactor remains the required verification gate.

## Revisit conditions

Revisit this decision only with measured evidence that the in-process bounded path cannot meet supported overhead, reliability or deployment requirements, or with an explicit product decision to authorize optional OTLP/daemon/agent work.
