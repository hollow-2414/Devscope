# DevScope

DevScope is a local-first runtime correctness and diagnostic layer for Java applications. The current supported path is an opt-in, in-process Spring Boot starter with bounded asynchronous capture, local persistence, replay, invariant evaluation, and deterministic diagnostic projection. The architecture is governed by [ADR-002](docs/adr/ADR-002-constrained-hybrid-runtime-architecture.md) and the module boundaries in [ADR-001](docs/adr/ADR-001-initial-delivery-architecture.md).

This repository is a development snapshot (`0.1.0-SNAPSHOT`), not a published release. APIs and defaults may change before a release is declared.

## Current Module Layout

- `devscope-bom`: Bill of Materials aligning DevScope modules and the pinned Spring Boot `3.4.1` baseline.
- `devscope-api`: Stable public capture and invariant contracts with zero framework, telemetry, storage, or CLI dependencies.
- `devscope-core`: IDs, clocks, validation and privacy primitives with no Spring, OTLP or CLI dependencies.
- `devscope-evidence`: Canonical immutable evidence model and completeness contracts with no framework or transport dependencies.
- `devscope-invariants`: Explicit invariant registration, evaluation, causal ordering and deterministic diagnostic projection.
- `devscope-storage`: Local bounded persistence, recovery, replay, query and bundle catalog.
- `devscope-spring-boot-autoconfigure` and `devscope-spring-boot-starter`: opt-in Spring runtime integrations and the shared canonical admission path.

Optional OTLP interoperability, a daemon or sidecar, a universal Java agent, a CLI and public source-plugin API are not required by the current direction and are not implemented as part of the supported runtime path.

## Prerequisites and verification

- **Java compiler target:** Java 21 (`--release 21`)
- **Verified build JDK:** Microsoft OpenJDK 21.0.12
- **Apache Maven:** 3.9.16 (the verified local build uses system Maven; a Maven wrapper is not currently committed)

Run the complete verification suite:

```text
mvn clean verify
```

For an offline environment with all artifacts already cached, use `mvn -o clean verify`. Tests are not silently skipped; Maven/Surefire reports the executed totals and any failures.

## Using the starter

Add `io.devscope:devscope-spring-boot-starter` at the repository's snapshot version to a Spring Boot 3.4.1 / Java 21 application. The starter is opt-in and exposes the existing application-facing capture and workflow contracts. Configure capture, privacy, storage, and optional adapters through the documented Spring properties; begin with the examples in [developer onboarding](docs/developer-onboarding.md) and [the stranger quickstart](docs/stranger-quickstart.md). The `samples/standalone-orders` project demonstrates the supported in-process shape.

## Privacy and limitations

DevScope applies the canonical evidence-admission, redaction/tokenization, validation, completeness, and bounded fail-open rules described in [ADR-002](docs/adr/ADR-002-constrained-hybrid-runtime-architecture.md). Do not commit keys, credentials, private configuration, local evidence bundles, generated reports, or machine-specific output. Caller-provided HMAC keys must be supplied at runtime and are never hardcoded or logged.

The current implementation does not provide a daemon, sidecar, universal Java agent, public plugin API, mandatory OTLP transport, automatic business-data repair, or complete cross-process investigation. JDBC and Spring Kafka capture are opt-in and bounded by their documented integration limits. Scoped loss accounting, retention calibration, source mapping, and optional OTLP transport remain unresolved or deferred; see [unresolved decisions](docs/unresolved-decisions.md).

## License

The Maven parent declares Apache License 2.0 metadata. A top-level license text file is not currently present, so treat this snapshot as not yet ready for external redistribution until the project owner adds the approved license file and confirms third-party notices.

## Documentation

- [Developer Preview quickstart](docs/developer-onboarding.md#developer-preview-quickstart)
- [Executable stranger quickstart](docs/stranger-quickstart.md)
- [Project Stage Rules (Universal)](AGENTS.md)
- [Canonical Evidence Model (Stage 1)](docs/architecture/evidence-model.md)
- [Compatibility Matrix](docs/compatibility-matrix.md)
- [ADR-001: Initial Delivery Architecture](docs/adr/ADR-001-initial-delivery-architecture.md)
- [ADR-002: Constrained Hybrid Runtime Architecture](docs/adr/ADR-002-constrained-hybrid-runtime-architecture.md)
- [Unresolved Engineering Decisions](docs/unresolved-decisions.md)
