# DevScope Compatibility Matrix

**Last updated:** 2026-12-10
**Current direction:** In-process constrained hybrid; see [ADR-002](adr/ADR-002-constrained-hybrid-runtime-architecture.md)

## Verified Build & Baseline Versions

| Component | Pinned / Verified Version | Status | Notes |
|---|---|---|---|
| Java Language Level | Java 21 (`--release 21`) | Verified | Compiled and tested with Microsoft OpenJDK `21.0.12` |
| Apache Maven | `3.9.16` | Verified | Maven Wrapper (`mvnw` / `mvnw.cmd`) pending generation (see [unresolved-decisions.md](unresolved-decisions.md)) |
| Spring Boot Baseline | `3.4.1` | Pinned in `devscope-bom` | Aligned via `org.springframework.boot:spring-boot-dependencies:3.4.1`. Spring Boot `4.x` is untested and unsupported. |
| JUnit Jupiter | `5.11.4` | Verified | Aligned with Spring Boot `3.4.1` BOM |
| AssertJ | `3.26.3` | Verified | Aligned with Spring Boot `3.4.1` BOM |

## Optional, Unpinned or Deferred Integrations

The following components remain optional, bounded or unverified. Their presence does not change the supported in-process runtime path:

All implemented adapters use the existing `DevScopeClient` / `DefaultDevScopeClient` path; they do not define alternate canonical evidence contracts. The internal `CanonicalEvidenceAdmission` helper is verified for the current Spring module and fixture source, but is not a public plugin or general source-ingestion API. `EvidenceCompleteness` and core loss counters remain bundle-level; `missingSources` alone does not establish that loss is outside an invariant's target scope.

| Component | Target Phase | Status |
|---|---|---|
| OpenTelemetry Java BOM & Semantic Conventions | Optional interoperability | Unpinned / Pending |
| OTLP Transport (`otlp-grpc` vs `otlp-http`) | Optional interoperability | Unresolved |
| JDBC execution adapter | Implemented opt-in adapter | H2 validated only; no universal JDBC-driver, ORM or reactive-driver claim |
| Spring Kafka | Implemented opt-in adapter | Spring Kafka 3.3.1 / Kafka client 3.8.1 validated with embedded-broker coverage; no generic client compatibility claim |
| Redis Client | Phase 6 | Unpinned / Pending |
| Hibernate / JPA | Phase 6 (conditional) | Deferred |
| Picocli (CLI) | Phase 7 | Unpinned / Pending |
