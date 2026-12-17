# DevScope — Production Engineering & Coding Manual

**Document type:** Engineering implementation manual
**Version:** 1.0
**Date:** 9 December 2026
**Initial ecosystem:** Java 21+ / Spring Boot
**Product direction:** Local-first runtime correctness and diagnostic integration layer with optional OpenTelemetry interoperability
**Status:** Foundational engineering manual; current runtime topology is governed by ADR-002, while older phased proposals remain historical context unless explicitly reauthorized.

> **Current architecture decision:** The accepted current direction is the constrained hybrid recorded in [ADR-002](docs/adr/ADR-002-constrained-hybrid-runtime-architecture.md). DevScope's supported runtime is an in-process Spring Boot starter with bounded asynchronous capture, local persistence/replay, explicit invariants and deterministic diagnostic projection. All sources use one canonical admission boundary with shared privacy, validation, provenance and completeness handling. OpenTelemetry/OTLP is optional interoperability work, not a required runtime dependency or the primary capture path. The daemon, sidecar, universal agent and public plugin ecosystem described in older proposed sections are not part of the current supported direction.

> **Purpose:** This is the implementation manual for building DevScope, not merely a product description or a research archive. It translates the findings from Research Challenges 03–08 into a concrete repository structure, module responsibilities, data contracts, runtime behaviour, implementation order, test strategy, security model and release gates. It deliberately distinguishes verified research observations from design choices that still need experimental validation.

---

# 0. How to use this manual

This document is the engineering source of truth for the first Java release. Use it together with the separate research dossier and product specification.

- **Research Dossier:** preserves the experiments, incident evidence, competitor comparisons and citations behind the decisions.
- **Product Specification:** defines the user problem, product boundaries and required capabilities.
- **This Engineering Manual:** defines how to implement, test, package and operate the product.

Do not begin by implementing every module. Follow the phase gates in Section 23. Each phase must produce a working, tested artifact before the next phase expands the system.

## 0.1 Requirement labels

| Label | Meaning |
|---|---|
| **Established requirement** | A product constraint or behaviour that must be implemented. |
| **Proposed design** | The concrete engineering approach selected for the first implementation. |
| **Unvalidated assumption** | A hypothesis that must be measured before it can be advertised or made mandatory. |
| **Deferred** | Explicitly outside the first release. |

## 0.2 Non-negotiable engineering rules

1. DevScope observes and diagnoses. It never changes application business data, repairs records, retries business operations, or applies code fixes.
2. No mandatory AI, paid API, cloud account, external telemetry service, Docker or hosted database.
3. The application must continue operating if DevScope is stopped, unavailable, misconfigured or overloaded.
4. Evidence capture must be bounded and non-blocking from the application’s perspective.
5. No synchronous database readback on every request or business operation.
6. No raw request/response body, credential, token, password, arbitrary SQL bind value or personal data by default.
7. A detected invariant violation is not automatically a proven root cause.
8. Every conclusion must be traceable to evidence, a rule version and an evaluation decision.
9. Missing evidence must remain missing. Never invent IDs, timestamps, transaction outcomes or causal links.
10. The product must report dropped, sampled, delayed and incomplete evidence explicitly.
11. Java/Spring Boot is the only initial runtime target. Do not dilute the first release with Python, Node.js, Go or .NET adapters.
12. Do not advertise the proposed <3% overhead or accuracy targets until independent benchmarks demonstrate them.

---

# 1. Product definition translated into engineering

## 1.1 What we are building

DevScope is a local-first runtime correctness and diagnostic layer for Java applications. It consumes runtime evidence, evaluates explicit business invariants, correlates a violation with the execution that produced it, and produces a concise, evidence-backed investigation report.

The initial product is not a replacement for Jaeger, SigNoz, Grafana, Aspire or an IDE debugger. It should reuse OpenTelemetry-compatible evidence and add a correctness layer those tools do not automatically provide.

## 1.2 First user-visible workflow

A developer should be able to:

1. Add the DevScope Spring Boot starter to a supported Java application.
2. Define or register a small number of important business invariants using Java APIs—not a new proprietary DSL.
3. Run the application with the local DevScope runtime/collector.
4. Exercise a workflow or reproduce a defect.
5. Receive a local report that says:
   - which invariant was evaluated;
   - whether it passed, failed or could not be evaluated;
   - which request, trace, transaction or message was associated with it;
   - which operation was the earliest supported localization point;
   - which evidence supports the result;
   - what evidence is missing;
   - what source method or operation should be inspected next, if mapping is available.
6. Open the corresponding trace in an existing observability tool or inspect the source in the IDE.

## 1.3 What DevScope must not claim

- “We found the root cause” when it only found a bad final state.
- “No violation occurred” when required evidence was dropped or never captured.
- “The system is healthy” because no rule fired.
- “All Java applications are supported” because a starter compiled on one Spring Boot version.
- “Less than 3% overhead” before measuring representative workloads.
- “Race conditions are detected” based on deterministic state-transition examples alone.

## 1.4 First release success definition

The first release is useful only if it demonstrates all of the following:

- Detects at least one independently reproduced silent business-state failure.
- Does not report violations for defined healthy and legitimate-exception controls.
- Correctly localizes the associated operation when evidence supports it.
- Abstains from naming a mechanism when distinguishing evidence is absent.
- Does not block or materially destabilize the instrumented application.
- Meets a measured, published resource profile—or clearly exposes which collection mode exceeds the target.
- Can be installed, started, used and removed without Docker or cloud services.

---

# 2. Architecture decision record

## ADR-001 — Initial delivery architecture

**Decision:** Build a Java-based local diagnostic runtime with three principal deliverables:

1. **Spring Boot Starter / Java SDK** — runs inside the application and captures only explicitly permitted evidence.
2. **Local DevScope Engine** — receives supported OpenTelemetry data and DevScope evidence, normalizes it, evaluates invariants and stores bounded local evidence.
3. **CLI** — starts/stops the local engine, validates configuration, imports evidence bundles, runs analysis and displays reports.

A future IntelliJ plugin will consume the same stable report/API contract. It is not part of the first functional milestone.

### Why this architecture

- The starter can observe domain boundaries and explicit invariant hooks that generic tracing cannot infer.
- The local engine separates heavier analysis and storage from application request threads.
- OTLP provides interoperability with existing instrumentation and trace viewers.
- A CLI is easier to validate and automate than a full desktop dashboard.
- A local engine avoids requiring a hosted service or Docker stack.
- The product can expose trace IDs and links rather than rebuilding a trace UI.

### Important trade-off

A separate local process introduces loopback transport, lifecycle management and resource cost. The starter must use a bounded asynchronous exporter/queue and must never wait indefinitely for the engine. If the engine is unavailable, evidence may be dropped according to policy and the application must continue.

Do not implement a custom network protocol before testing the standard OpenTelemetry OTLP protocol and its queue/retry behaviour. Add a DevScope-specific OTLP-compatible payload only when a concrete evidence type cannot be represented safely with standard spans/events/attributes.

### Runtime topology

```text
┌──────────────────────────── Java / Spring Boot Application ────────────────────────────┐
│                                                                                         │
│  HTTP / Service / Transaction / Kafka / Redis / JDBC boundaries                         │
│        │                                                                                │
│        ├── OpenTelemetry Java instrumentation                                            │
│        │                                                                                │
│        └── DevScope Spring Boot Starter                                                 │
│              ├── explicit invariant hooks                                               │
│              ├── allowlisted domain evidence                                            │
│              ├── redaction and attribute validation                                     │
│              └── bounded asynchronous export queue                                      │
└───────────────────────────────────────┬─────────────────────────────────────────────────┘
                                        │ OTLP / loopback only by default
                                        ▼
┌────────────────────────────── Local DevScope Engine ───────────────────────────────────┐
│  OTLP receiver → validation → normalization → correlation/evidence graph               │
│       → invariant evaluator → localization/hypothesis ranker → report generator         │
│       → bounded local evidence store                                                    │
└──────────────────────────────────────┬─────────────────────────────────────────────────┘
                                       │
                        ┌──────────────┴──────────────┐
                        ▼                             ▼
                 DevScope CLI                Existing trace viewer
             inspect / analyze / report       Jaeger / Aspire / etc.
                        │
                        ▼
                Future IntelliJ plugin
```

## ADR-002 — Do not build a new trace UI first

**Decision:** Reuse existing trace viewers. DevScope reports should contain trace/span identifiers and optional deep links where a viewer URL template is configured.

**Reason:** The differentiated capability under test is correctness evaluation and evidence-backed localization, not another waterfall UI.

## ADR-003 — No automatic test-to-invariant extraction in v1

**Decision:** Start with explicit Java invariant APIs and reusable application reconciliation logic. Investigate test-derived extraction only after the core evidence model is validated.

**Reason:** Challenge 07 research on T2C shows test-derived checkers are limited by existing test assertions and require non-trivial static/dynamic analysis. Saleor Challenge 08 also showed that a relevant reconciliation invariant existed outside the test assertion that would have been needed.

## ADR-004 — No universal “root cause” engine

**Decision:** Implement deterministic detection, localization and bounded hypothesis ranking. The engine must label its conclusion level.

**Reason:** Observability boundaries may reveal the operation but not framework-internal causes. A correct abstention is better than a confident false explanation.

---

# 3. Technology baseline and dependency policy

## 3.1 Initial baseline

| Area | Initial choice | Notes |
|---|---|---|
| Language | Java 21 | Compile with `--release 21`; test on the declared supported JDK matrix. |
| Build | Maven Wrapper | Pin Maven version in the repository. |
| Framework | Spring Boot 3.x baseline | Select and pin one exact supported minor before coding. Do not claim Boot 4 compatibility until tested. |
| Telemetry API | OpenTelemetry Java | Pin compatible API, SDK and instrumentation BOM versions. |
| Transport | OTLP/gRPC or OTLP/HTTP | Benchmark both; choose one default and document ports. |
| Local persistence | Segmented append-only evidence files for first engine | Avoid requiring a database server. Evaluate SQLite only if query/index needs justify it. |
| CLI | Picocli | Local command-line workflow. |
| Serialization | Protobuf for OTLP; Jackson only for configuration/report JSON | Strict schemas and size limits. |
| Testing | JUnit 5, AssertJ, Mockito where useful, Testcontainers only in integration-test profile | Core tests must not require Docker. |
| Performance | JMH for microbenchmarks; JFR/async-profiler for profiling | End-to-end application benchmarks are mandatory. |
| Packaging | Native-independent JVM distribution first | Native image is optional and deferred until compatibility is stable. |

**Version pinning rule:** Do not copy “latest” dependency versions into the POM. Before the first implementation commit, create `docs/compatibility-matrix.md` containing the exact JDK, Spring Boot, OpenTelemetry, Maven and database versions tested. Upgrade dependencies through reviewed pull requests with compatibility tests.

## 3.2 Dependency rules

- Prefer stable, maintained libraries with permissive licenses.
- Avoid adding a dependency for a trivial helper.
- No runtime dependency may make a paid service mandatory.
- No dependency may silently send telemetry externally.
- Keep runtime dependencies separate from test and build dependencies.
- Generate an SBOM for release artifacts.
- Scan dependencies for known vulnerabilities.
- Review transitive licenses.
- Pin versions and use reproducible builds.
- Do not introduce Lombok merely to reduce boilerplate; keep public API behaviour explicit.
- Do not introduce a large database, search engine or message broker into the local engine.

## 3.3 Maven module layout

Use a Maven multi-module repository with explicit dependency direction.

```text
devscope/
├── pom.xml
├── mvnw
├── mvnw.cmd
├── .mvn/wrapper/
├── README.md
├── LICENSE
├── NOTICE
├── CONTRIBUTING.md
├── SECURITY.md
├── CODE_OF_CONDUCT.md
├── CHANGELOG.md
├── .gitignore
├── .editorconfig
├── .github/
│   └── workflows/
│       ├── ci.yml
│       ├── dependency-review.yml
│       └── release.yml
├── docs/
│   ├── architecture/
│   ├── adr/
│   ├── compatibility-matrix.md
│   ├── threat-model.md
│   ├── privacy-model.md
│   ├── configuration-reference.md
│   ├── invariant-authoring-guide.md
│   ├── performance-methodology.md
│   └── operations.md
├── devscope-bom/
├── devscope-api/
├── devscope-core/
├── devscope-evidence/
├── devscope-invariants/
├── devscope-diagnostics/
├── devscope-storage/
├── devscope-otlp/
├── devscope-engine/
├── devscope-cli/
├── devscope-spring-boot-autoconfigure/
├── devscope-spring-boot-starter/
├── devscope-testkit/
└── devscope-integration-tests/
```

### Module responsibilities and dependency direction

| Module | Responsibility | Must not depend on |
|---|---|---|
| `devscope-bom` | Align public dependency versions | Application runtime modules |
| `devscope-api` | Stable public types, interfaces, annotations and configuration contracts | Spring Boot, storage, CLI |
| `devscope-core` | IDs, clocks, validation utilities, bounded primitives and shared errors | Spring, OTLP transport, CLI |
| `devscope-evidence` | Normalized evidence model and evidence completeness metadata | Domain-specific application code |
| `devscope-invariants` | Invariant definitions, evaluation context, outcomes and evaluators | OTLP server, CLI, storage implementation |
| `devscope-diagnostics` | Correlation, localization, evidence sufficiency, hypothesis ranking and reports | Spring Boot starter |
| `devscope-storage` | Append-only segment writer/reader, retention and recovery | Application domain |
| `devscope-otlp` | OTLP receiver/export adapters and protocol mapping | Business invariant definitions |
| `devscope-engine` | Wires receiver, storage, evaluator and report services | Spring Boot application code |
| `devscope-cli` | User commands and presentation | Internal implementation details where public services suffice |
| `devscope-spring-boot-autoconfigure` | Spring conditional configuration and lifecycle | CLI |
| `devscope-spring-boot-starter` | Convenient dependency for application integration | Engine internals |
| `devscope-testkit` | Test fixtures and invariant testing helpers | Production runtime |
| `devscope-integration-tests` | End-to-end tests against sample applications | Published runtime API |

**Dependency rule:** `devscope-api` is the stable zero-dependency public contract seam; `devscope-core` depends only on `devscope-api`; `devscope-evidence` depends only on `devscope-api` and `devscope-core`; `devscope-invariants` depends on `devscope-api`, `devscope-core`, and `devscope-evidence`. `devscope-api` must never depend on `devscope-evidence` or `devscope-invariants` (avoiding any cyclic dependency). Avoid circular module dependencies. The engine may depend on all implementation modules; the Spring starter must not depend on the CLI.

---

# 4. Public API design

Public APIs are a long-term compatibility promise. Keep them small, immutable, documented and versioned.

## 4.1 API design principles

- Prefer interfaces and immutable records.
- Use explicit names; avoid generic `Map<String,Object>` as the only contract.
- Use `Optional` only for genuinely optional single values; do not use null to mean several different states.
- Use enums for finite outcome states.
- Validate configuration at startup.
- Never expose internal mutable buffers.
- Avoid exposing OpenTelemetry SDK implementation classes in the core API.
- Mark experimental APIs clearly and do not promise semantic stability until released.
- Do not make the application depend on DevScope's internal diagnostic result classes.

## 4.2 Suggested public API surface

```java
package io.devscope.api.invariant;

public interface Invariant {
    String id();
    String version();
    String description();
    InvariantMetadata metadata();
    EvidenceRequirements requirements();
    InvariantEvaluationResult evaluate(InvariantEvaluationContext context);
}

public interface InvariantRegistry {
    void register(Invariant invariant);
    Optional<Invariant> find(String id, String version);
    List<InvariantDescriptor> descriptors();
}
```

The final signatures should be refined during the API module phase. The example defines conceptual boundaries, not permission to expose mutable internals.

## 4.3 Invariant authoring model

Start with Java-defined invariants. Avoid a proprietary DSL in v1.

An invariant must declare:

- Stable ID and version.
- Human-readable description.
- Domain scope and entity identity strategy.
- Required evidence fields.
- Evaluation boundary.
- Predicate.
- Legitimate exceptions.
- Eventual-consistency grace period, if relevant.
- Severity and owner metadata.
- Whether evaluation is safe in production, staging or test only.

Example conceptual contract:

```java
public final class RideLifecycleInvariant implements Invariant {

    @Override
    public String id() {
        return "ride.lifecycle.completed-requires-started";
    }

    @Override
    public String version() {
        return "1.0.0";
    }

    @Override
    public String description() {
        return "A completed ride must have previously reached RIDE_STARTED.";
    }

    @Override
    public EvidenceRequirements requirements() {
        return EvidenceRequirements.builder()
            .required("ride.id")
            .required("ride.previousStatus")
            .required("ride.newStatus")
            .required("operation.id")
            .build();
    }

    @Override
    public InvariantEvaluationResult evaluate(InvariantEvaluationContext context) {
        // Predicate only. No database query, network call, file I/O, or mutation.
        // Return SATISFIED, VIOLATED, INCONCLUSIVE, CONTRADICTORY, or NOT_EVALUATED.
        throw new UnsupportedOperationException("Implement in the invariant module");
    }
}
```

**Critical rule:** Invariant evaluation must be a pure operation over a supplied evidence snapshot. It must not issue database queries or call remote services.

## 4.4 How invariants are registered

Stage 2 supports explicit programmatic registration only (`InvariantRegistry.register(Invariant)`), with strict validation and duplicate `(id, version)` rejection.

Future Spring integration phases may add Spring bean registration, but DevScope must not automatically scan the entire classpath, use annotation-driven discovery in Stage 2, or instantiate arbitrary classes named in untrusted configuration via reflection.

## 4.5 Exceptions and consistency windows

Every invariant must define how legitimate exceptions are handled. Examples:

- Inventory is not decremented when `manage_inventory=false`.
- A cross-service projection may lag for a defined eventual-consistency window.
- A ride may be cancelled before starting if the domain permits it.
- A payment authorization may exist without capture while the payment is pending.

Never hardcode business exceptions into the generic engine. The application must express them in its invariant implementation or configuration.

An invariant that needs a grace period must state whether the window is measured from event time, transaction commit time or observed time. Store the selected basis in the invariant metadata and report.

---

# 5. Canonical evidence model

This is the most important shared contract. All collectors and adapters must normalize into it.

## 5.1 Evidence event fields

Every event should contain the following logical fields:

| Field | Type | Required | Meaning |
|---|---|---:|---|
| `eventId` | UUID/128-bit ID | Yes | Unique event identity |
| `schemaVersion` | String | Yes | Evidence schema version |
| `eventType` | Enum/string | Yes | HTTP, DB, transaction, message, state change, invariant boundary, etc. |
| `observedAt` | Instant | Yes | When DevScope observed it |
| `sourceTimestamp` | Instant/optional | No | Original timestamp when available |
| `clockSource` | Enum | Yes | SYSTEM, MONOTONIC_DERIVED, UNKNOWN |
| `serviceName` | String | Yes | Logical service |
| `serviceInstanceId` | String/optional | No | Process instance identity |
| `environment` | String/optional | No | local/test/staging/prod label |
| `traceId` | 128-bit hex/optional | No | W3C trace identity |
| `spanId` | 64-bit hex/optional | No | W3C span identity |
| `parentSpanId` | 64-bit hex/optional | No | Parent span |
| `transactionId` | String/optional | No | Application transaction correlation |
| `messageId` | String/optional | No | Messaging correlation |
| `entityType` | String/optional | No | Domain entity type |
| `entityId` | Tokenized string/optional | No | Allowlisted entity identifier |
| `operationName` | String | Yes | Operation being observed |
| `outcome` | Enum | Yes | SUCCESS, FAILURE, UNKNOWN, NOT_APPLICABLE |
| `attributes` | Typed map | Yes | Allowlisted scalar attributes |
| `evidenceOrigin` | Enum | Yes | OTel, starter hook, invariant hook, imported bundle |
| `completeness` | Object | Yes | Missing, sampled, dropped and unsupported evidence indicators |

Use a monotonic clock for local duration measurement. Wall-clock timestamps from separate services are not enough to establish a total causal order. Prefer parent-child relationships and message correlation; represent uncertain ordering explicitly.

## 5.2 Event types

Initial event types:

- `HTTP_SERVER`
- `HTTP_CLIENT`
- `DB_CLIENT`
- `TRANSACTION_BEGIN`
- `TRANSACTION_COMMIT`
- `TRANSACTION_ROLLBACK`
- `MESSAGE_PUBLISH`
- `MESSAGE_CONSUME`
- `CACHE_OPERATION`
- `DOMAIN_STATE_CHANGE`
- `INVARIANT_BOUNDARY`
- `INVARIANT_RESULT`
- `COLLECTION_GAP`
- `EXPORT_FAILURE`
- `EVIDENCE_DROPPED`

Do not create a new event type for every framework method. Event types should describe stable semantic categories.

## 5.3 Typed attributes

Allowed attribute value types:

- Boolean
- Bounded integer
- Bounded decimal
- Short string
- Enumerated string
- Tokenized identifier

Disallow arbitrary nested objects and unbounded payloads in the first release. Enforce limits on key length, value length, number of attributes per event and total serialized event size.

## 5.4 Evidence completeness

Every analysis window must carry a completeness summary:

```text
EvidenceCompleteness
  expectedSources
  observedSources
  missingSources
  droppedEventCount
  queueOverflowCount
  samplingApplied
  truncatedAttributeCount
  unsupportedEventCount
  clockUncertainty
  transactionBoundaryKnown
  correlationKnown
  stateSnapshotComplete
```

A missing field is not equivalent to an empty value. An absent event is not proof that the operation did not occur.

## 5.5 Identity and privacy

- Do not store raw customer IDs by default.
- Use local keyed HMAC tokenization when stable correlation is required.
- Keep the HMAC key local and permission-restricted.
- Do not use plain unsalted hashes for predictable identifiers.
- Never capture authorization headers, cookies, JWTs, passwords, payment details or raw message bodies by default.
- Redact before the event enters the queue, not after persistence.
- Make allowlists explicit and reviewable.
- Provide a “show effective capture policy” command.

---

# 6. Runtime collection design

## 6.1 Collection modes

Support explicit modes rather than one hidden global behaviour.

| Mode | Purpose | Collection behaviour |
|---|---|---|
| `disabled` | Zero DevScope capture | No runtime collection |
| `development` | Local investigation | Richer allowlisted evidence, short retention |
| `test` | Deterministic test validation | Full permitted evidence, test-scoped retention |
| `staging` | Controlled validation | Selective evidence and bounded retention |
| `production-safe` | Conservative observation | Minimal metadata, strict limits, no expensive state readbacks |

The mode changes capture policy, not the correctness semantics of a rule.

## 6.2 Collection sources for Java/Spring Boot

Implement in this order:

1. OpenTelemetry spans already emitted by the application.
2. Spring HTTP server/client boundaries.
3. Explicit DevScope invariant/state-change hooks.
4. Spring transaction lifecycle metadata.
5. JDBC operation metadata where available.
6. Kafka producer/consumer metadata and correlation.
7. Redis command metadata only where a supported client integration is available.
8. Hibernate/JPA-specific hooks only after correctness and overhead validation.

Do not start with bytecode instrumentation of every method. Do not collect every SQL bind parameter. Do not add database readbacks to normal request paths.

## 6.3 OpenTelemetry interoperability

DevScope must:

- Accept standard OTLP data.
- Preserve trace/span IDs and parent relationships.
- Preserve resource attributes needed to identify service and deployment.
- Preserve timestamps and span status.
- Understand standard HTTP, database and messaging semantic attributes where available.
- Preserve unknown attributes only when allowed by privacy and size policy.
- Report unsupported semantic conventions rather than silently discarding them.
- Avoid requiring developers to replace their existing OTel setup.

Create an explicit mapping table from OTel fields to the canonical evidence model. Pin the semantic-convention version used by tests.

## 6.4 Bounded asynchronous export

The application path must not wait for the local engine.

Proposed design:

```text
Application callback
   → allowlist + redact + size-check
   → bounded queue
   → batch exporter worker
   → OTLP loopback transport
   → local engine
```

Requirements:

- Fixed maximum queue capacity.
- Fixed maximum batch size.
- Fixed maximum event size.
- Bounded export timeout.
- Bounded retry count and retry duration.
- No unbounded executor queue.
- No caller-runs rejection policy if it can execute export work on an application thread.
- Drop policy must be explicit and observable.
- Shutdown flush has a strict deadline.
- Queue overflow increments counters and creates a collection-gap signal when possible.
- No recursive telemetry about telemetry failures without rate limiting.

**Important:** Asynchronous export does not prove low overhead. Serialization, allocation, context lookup, locks, queue contention and GC still cost CPU. Benchmark the whole application.

## 6.5 Ring buffer decision

A bounded ring buffer is a candidate, not a proven requirement. Evaluate at least:

- A bounded multi-producer/single-consumer queue.
- A preallocated ring buffer.
- The standard OpenTelemetry BatchSpanProcessor queue.

Measure throughput, allocation rate, CPU, p95/p99 application latency, drop rate and ordering under load. Choose the simplest implementation that meets the measured gates. Do not write a custom lock-free structure without evidence that standard primitives are insufficient.

## 6.6 Failure isolation

If the engine is unavailable:

- Application requests continue.
- Export attempts stop after bounded retries.
- Queue capacity remains bounded.
- Events are dropped according to configured policy.
- A local counter/health status indicates evidence loss.
- The application does not enter a retry storm.
- DevScope does not log every dropped event individually.

If the application is shutting down, flush only within a configured deadline. Never hold application shutdown indefinitely.

---

# 7. Invariant evaluation engine

## 7.1 Evaluation lifecycle

```text
Evidence received
    ↓
Schema and size validation
    ↓
Redaction / policy verification
    ↓
Normalization
    ↓
Correlation and scope assembly
    ↓
Evidence completeness check
    ↓
Invariant requirements check
    ↓
Pure invariant evaluation
    ↓
SATISFIED / VIOLATED / INCONCLUSIVE / CONTRADICTORY / NOT_EVALUATED
    ↓
(Stage 3+) Localization and bounded hypothesis analysis
    ↓
Persist report and supporting evidence references
```

## 7.2 Result states

Use exactly these five primary evaluation statuses, paired with an explicit `EvaluationReasonCode`:

- `SATISFIED` — required evidence is sufficient and complete for the declared scope, the evaluation boundary applies, the evidence is non-contradictory, and the predicate held.
- `VIOLATED` — required evidence is sufficient and complete for the declared scope, the evaluation boundary applies, the evidence is non-contradictory, and the predicate failed without an applicable exception.
- `INCONCLUSIVE` — required evidence is missing, potentially lost in a relevant scope, sampled in a way that affects requirements, or insufficient to establish causal ordering or population completeness. Never collapse `INCONCLUSIVE` into `SATISFIED`.
- `CONTRADICTORY` — captured evidence contains mutually incompatible facts that cannot consistently describe the same relevant scope (e.g., both commit and rollback for the same transaction, or conflicting state history).
- `NOT_EVALUATED` — the invariant does not apply (`SCOPE_NOT_APPLICABLE`), an explicit exception applies (`EXPLICIT_EXCEPTION`), an eventual-consistency grace window is still active (`WITHIN_GRACE_WINDOW`), the environment is disallowed (`ENVIRONMENT_RESTRICTED`), or the evaluator threw an exception (`EVALUATOR_ERROR`).

> *Revision note (Stage 2 architecture review):* Earlier draft status names (`PASS`, `VIOLATION`, `INSUFFICIENT_EVIDENCE`, `NOT_APPLICABLE`, `EVALUATION_ERROR`) were replaced by these five statuses plus `EvaluationReasonCode` to separate `CONTRADICTORY` from `INCONCLUSIVE` and to distinguish non-evaluation reasons cleanly without exposing implementation details.

## 7.3 Evaluation context

The evaluator receives an immutable snapshot containing:

- Scope identity.
- Invariant version.
- Evidence references.
- Typed state values.
- Event ordering constraints.
- Completeness metadata.
- Consistency-window metadata.
- Explicit exception flags.

The evaluator must not receive unrestricted access to Spring beans, repositories, network clients or application databases.

## 7.4 Initial invariant families

Implement only a small number of generic families first:

1. **State transition:** permitted state A → B transitions.
2. **Required predecessor:** terminal state requires prior state.
3. **Uniqueness:** one active owner/assignment per entity.
4. **Counter reconciliation:** stored counter equals an explicitly supplied aggregate.
5. **Event/state consistency:** event outcome agrees with observed state.
6. **Idempotency:** duplicate message/command does not create duplicate effects.
7. **Transaction consistency:** required writes either commit together or are reported as inconsistent when evidence proves otherwise.

Do not attempt arbitrary business-rule inference in v1.

## 7.5 Eventual consistency

An invariant spanning services must declare a consistency model:

- Strongly consistent at transaction commit.
- Eventually consistent within a fixed grace window.
- Monotonic progress expected.
- Compensating action allowed.
- Explicit terminal failure condition.

For eventual consistency, do not report a violation immediately unless the invariant says it is immediately enforceable. Schedule evaluation after the declared grace window using already captured evidence. Do not perform repeated database polling by default.

## 7.6 Reconciliation reuse

A valuable source of invariants is existing application logic such as nightly reconciliation jobs. Provide a documented pattern to extract the predicate into a pure reusable function and invoke it both from the scheduled reconciliation and DevScope boundary hook.

Do not have DevScope invoke the entire reconciliation job. It may have side effects, large scans or expensive queries.

---

# 8. Correlation, localization and diagnostic reasoning

## 8.1 Correlation hierarchy

Use the strongest available relation:

1. Trace/span parent-child relationship.
2. Explicit transaction ID.
3. Message ID plus producer/consumer correlation.
4. Explicit domain entity ID.
5. Service instance and operation time window.
6. Timestamp proximity only as weak supporting evidence.

Never claim a causal link based only on temporal proximity.

## 8.2 Async boundaries

For Kafka and other messaging:

- Preserve message ID where safe.
- Preserve trace context in message headers.
- Record producer and consumer spans.
- Record topic, partition and offset only if allowed and bounded.
- Distinguish publish acknowledgement from consumer processing success.
- Distinguish retry, redelivery and dead-letter movement.
- Do not infer exactly-once processing from an idempotent result.
- Report missing propagation as a correlation gap.

For Redis:

- Record operation category and safe key classification, not raw values by default.
- Preserve command outcome and duration.
- Do not capture arbitrary values or secrets.
- Do not claim lock ownership or race ordering unless the required token/sequence evidence was explicitly captured.

## 8.3 Localization levels

Every report must identify the highest supported level:

| Level | Meaning |
|---|---|
| `L0_NO_LOCALIZATION` | Violation detected but no responsible operation can be linked |
| `L1_REQUEST` | Request/trace associated |
| `L2_TRANSACTION` | Transaction or message processing scope associated |
| `L3_OPERATION` | Specific DB/HTTP/message/domain operation associated |
| `L4_SOURCE_SYMBOL` | Class/method/source location mapped with verified build metadata |
| `L5_MECHANISM` | Technical mechanism supported by distinguishing evidence |

A lower level is not a failed diagnosis if the necessary evidence was not captured.

## 8.4 Hypothesis ranking

The initial engine should use transparent deterministic rules, not opaque machine learning.

A hypothesis must include:

- Hypothesis ID and version.
- Required evidence.
- Supporting evidence references.
- Contradicting evidence references.
- Missing evidence.
- Confidence category.
- Why it was ranked at this level.
- What observation would distinguish it from alternatives.

Allowed categories:

- `CONFIRMED_BY_DIRECT_EVIDENCE`
- `SUPPORTED`
- `CANDIDATE`
- `INCONCLUSIVE`

Do not invent a numeric probability. A future numeric score requires calibration against a blind incident corpus.

## 8.5 Root-cause wording policy

Examples:

**Good:** “The stock allocation invariant failed after the `deallocate_stock` operation. The available SQL span does not include bound IDs or ORM batch inputs, so the duplicate-key CASE mechanism is not established. Inspect the `bulk_update` call and its input collection.”

**Bad:** “Django bulk_update caused the bug” when the engine has only observed a mismatched final counter.

**Good:** “The ride reached `COMPLETED`, but the captured lifecycle evidence contains no preceding `RIDE_STARTED` transition. The event history may be incomplete; causal attribution is withheld.”

**Bad:** “The service skipped RIDE_STARTED” when the event may have been dropped or emitted elsewhere.

---

# 9. Source mapping and developer guidance

## 9.1 First release

Start with operation names, instrumentation scope and trace/span references. Do not promise exact source line mapping in the first milestone.

## 9.2 Later source mapping

To map a runtime operation to source code safely, require:

- Build artifact identifier or Git commit SHA.
- Service name and version.
- Class and method metadata from instrumentation.
- Source map/debug symbol availability.
- A stable mapping between deployed artifact and checked-out source.

If build identity is missing or mismatched, show the operation name but do not link to a potentially wrong source file.

## 9.3 IDE integration

The future IntelliJ plugin must consume a versioned local report API. It should:

- Display invariant violations.
- Show supporting and missing evidence.
- Open a trace in the configured viewer.
- Navigate to a verified class/method when source mapping is available.
- Suggest a breakpoint location as a hint, not an instruction.
- Never edit source code automatically.
- Never require cloud login.

Do not begin IDE plugin work until the CLI/report contract is stable.

---

# 10. Local engine and storage

## 10.1 Local engine responsibilities

- Bind to loopback only by default.
- Receive OTLP.
- Validate and normalize events.
- Maintain bounded in-memory correlation windows.
- Evaluate invariants.
- Persist evidence and reports.
- Expose local health and report APIs.
- Enforce retention and size limits.
- Provide graceful shutdown and crash recovery.

## 10.2 Network security

Default bind address must be `127.0.0.1` / `::1`, not `0.0.0.0`.

If remote ingestion is ever supported, it must be explicitly enabled and protected by authentication, TLS, rate limits and documented threat controls. Remote ingestion is deferred from v1.

## 10.3 Storage choice

**Proposed v1:** bounded append-only segment files with a versioned record format and a small local metadata index.

Why:

- No database server.
- Predictable sequential writes.
- Simple local packaging.
- Easier bounded retention.
- Evidence bundles can be copied for reproducible analysis.

Do not invent a custom binary format casually. Use a documented envelope with schema version, record length, checksum and payload encoding. A crash during write must not corrupt all earlier segments.

Evaluate SQLite if query/index requirements become substantial. Any change must compare operational complexity, memory, performance, recovery and licensing.

## 10.4 Storage layout

```text
~/.devscope/
├── config/
│   └── config.yaml
├── data/
│   ├── segments/
│   │   ├── 000001.dse
│   │   └── 000002.dse
│   ├── index/
│   └── reports/
├── logs/
└── keys/
    └── local-hmac.key
```

On Windows, use the platform application-data directory rather than hardcoding a Unix path. Resolve paths through a platform-aware path provider.

## 10.5 Segment format requirements

Each segment must include:

- Magic header.
- Format version.
- Segment ID.
- Creation timestamp.
- Record count or footer index.
- Length-prefixed records.
- Per-record checksum.
- Footer/checkpoint where possible.

On startup:

1. Enumerate segments in order.
2. Validate headers.
3. Scan records until the first invalid/truncated record.
4. Preserve valid prior records.
5. Quarantine the damaged tail/segment.
6. Record a recovery warning.
7. Continue without treating corrupt evidence as valid.

## 10.6 Retention and disk limits

Configuration must include:

- Maximum total storage bytes.
- Maximum age.
- Maximum segment size.
- Maximum report count.
- Export bundle size limit.
- Retention policy by environment.

Delete oldest eligible segments only after verifying they are not pinned by an active report/export. Never silently delete evidence while an analysis is running. Emit a retention event.

---

# 11. CLI specification

Use a stable command hierarchy. Keep command output concise and scriptable.

## 11.1 Initial commands

```bash
devscope --version
devscope init
devscope config validate
devscope engine start
devscope engine status
devscope engine stop
devscope analyze --since 10m
devscope report list
devscope report show <report-id>
devscope evidence export --report <report-id> --output incident.dse
devscope evidence inspect incident.dse
devscope doctor
```

Exact flags can evolve before the first stable release. Once published, follow semantic versioning.

## 11.2 Command behaviour

### `init`
- Create default configuration.
- Create data/log directories.
- Generate local HMAC key with restrictive permissions.
- Do not overwrite existing user configuration without confirmation.

### `config validate`
- Parse config.
- Validate types, ranges and unknown keys.
- Validate local paths and permissions.
- Display effective capture policy.
- Never print secrets.

### `engine start`
- Validate config.
- Acquire process lock.
- Bind loopback listener.
- Recover storage.
- Start bounded workers.
- Expose health status.
- Fail clearly if the port is occupied.

### `engine status`
- Show process state, version, uptime, listener, storage use, queue health, dropped events and last analysis time.

### `analyze`
- Analyse an explicit time window or evidence bundle.
- Do not run unbounded analysis by default.
- State when the window is incomplete or sampled.

### `report show`
- Show result, evidence, localization level, confidence category, missing evidence and next investigation step.
- Never show redacted values.

### `evidence export`
- Export only selected evidence.
- Apply redaction again at export.
- Include schema and tool version.
- Require explicit user action.
- Display a warning that evidence may contain sensitive operational metadata.

### `doctor`
- Check Java compatibility, config, permissions, port, disk space, storage health, engine health and telemetry connectivity.
- Do not upload diagnostic information.

## 11.3 Exit codes

Define stable exit codes, for example:

| Code | Meaning |
|---:|---|
| 0 | Command succeeded |
| 1 | General command failure |
| 2 | Invalid arguments/configuration |
| 3 | Engine unavailable |
| 4 | Evidence bundle invalid/incompatible |
| 5 | Analysis completed with invariant violation |
| 6 | Analysis incomplete/insufficient evidence |
| 7 | Storage or recovery error |

Document whether a violation exit code is intended for CI use. Do not change exit-code meaning between patch releases.

---

# 12. Configuration specification

Use YAML for human-edited configuration, with strict schema validation.

Example initial configuration:

```yaml
devscope:
  enabled: true
  mode: development

  service:
    name: rideshare-ride-service
    environment: local
    version: 0.1.0

  transport:
    protocol: otlp-grpc
    endpoint: http://127.0.0.1:4317
    timeout: 500ms

  capture:
    max-queue-size: 8192
    max-batch-size: 256
    max-event-bytes: 8192
    max-attributes-per-event: 32
    include-sql-bind-values: false
    include-request-bodies: false
    include-message-bodies: false

  privacy:
    redact-before-export: true
    identifier-mode: hmac
    allowlisted-attributes:
      - service.name
      - http.request.method
      - http.route
      - db.system
      - messaging.destination.name

  storage:
    directory: ${user.home}/.devscope
    max-total-bytes: 536870912
    max-age: 24h
    segment-size-bytes: 16777216

  analysis:
    max-window: 15m
    max-events-per-analysis: 100000
    require-complete-evidence: true

  shutdown:
    flush-timeout: 2s
```

This is a proposed example, not a final schema. Validate every field and reject invalid ranges. Never allow arbitrary configuration to instantiate arbitrary classes or load remote code.

---

# 13. Spring Boot integration

## 13.1 Starter responsibilities

The starter should:

- Provide auto-configuration only when enabled.
- Register the DevScope publisher and invariant registry.
- Integrate with the application's existing OpenTelemetry SDK where possible.
- Avoid creating a second competing global OTel SDK.
- Provide explicit lifecycle hooks.
- Expose health/status metrics without recursive high-volume telemetry.
- Support opt-out per environment.
- Fail open: a DevScope startup failure must not prevent the application from serving requests unless the developer explicitly configures strict test mode.

## 13.2 Auto-configuration rules

Use Spring Boot conditional configuration:

- `@ConditionalOnProperty` for `devscope.enabled`.
- `@ConditionalOnClass` for optional integrations.
- `@ConditionalOnMissingBean` for user overrides.
- Separate configuration classes for HTTP, JDBC, Kafka and Redis integrations.
- Avoid eager initialization of expensive integrations.
- Do not scan all application packages without explicit instruction.

## 13.3 Transaction hooks

Transaction integration must distinguish:

- Transaction started.
- Commit requested.
- Commit succeeded.
- Rollback completed.
- Outcome unknown.

Do not report a transaction as committed merely because a method returned. Use transaction synchronization callbacks where supported, and test propagation modes, nested transactions and rollback-only cases.

Do not query the database after every commit. Invariant checks should operate on captured state/events or explicitly configured sampling/test hooks. If an invariant requires a database readback, that must be an opt-in validation mode with a measured cost and a clearly defined consistency boundary.

## 13.4 Domain state-change hooks

Provide a small explicit API for recording safe state changes:

```java
devScope.stateChange()
    .entityType("ride")
    .entityId(rideId)
    .attribute("previousStatus", previousStatus.name())
    .attribute("newStatus", newStatus.name())
    .operation("RideService.completeRide")
    .record();
```

The builder must validate names and values, redact/tokenize identifiers, enforce size limits and publish asynchronously. It must not retain application objects or serialize arbitrary objects via `toString()`.

---

# 14. Database, messaging and cache integrations

## 14.1 JDBC

Initial JDBC integration should capture:

- Database system.
- Operation category.
- Sanitized statement fingerprint, not raw bind values.
- Duration.
- Success/failure.
- Trace/span linkage.
- Transaction association when available.

Do not capture full SQL by default if it may contain literals. Prefer normalized statement fingerprints and standard OTel attributes. Any SQL parsing must be bounded and defensive.

## 14.2 Hibernate/JPA

Defer deep ORM-specific instrumentation until generic JDBC and explicit domain hooks are stable.

When implemented, it must answer:

- Which entity operation occurred?
- Was SQL generated/batched?
- Was the transaction committed?
- Is entity identity safe to record?
- Can duplicate entity keys or batch inputs be detected without exposing values?
- Does instrumentation alter flush timing or lazy-loading behaviour?

Never force a flush merely to collect evidence.

## 14.3 Kafka

Capture only metadata needed for correlation and correctness:

- Topic.
- Producer/consumer operation.
- Message key only if explicitly allowlisted/tokenized.
- Message ID if available.
- Trace context.
- Partition and offset when safe.
- Delivery attempt/redelivery metadata where available.
- Acknowledgement/commit outcome where supported.

Do not capture payloads by default. Distinguish a producer send success from downstream business processing success.

## 14.4 Redis

Start with command category, duration, success/failure and safe key classification. More detailed lock/claim diagnostics require explicit hooks and must never expose secret values or arbitrary cache payloads.

## 14.5 Transactional outbox

Support the general evidence pattern:

- Domain transaction committed.
- Outbox row created in same transaction.
- Publisher attempted delivery.
- Broker acknowledged or failed.
- Outbox state changed.
- Consumer received message.
- Consumer transaction outcome observed.

Do not assume that an outbox row being marked SENT proves downstream business completion. Keep each stage separate.

---

# 15. Security, privacy and trust model

## 15.1 Threat model

Protect against:

- Accidental leakage of credentials, tokens or personal data.
- Malicious or malformed telemetry payloads.
- Oversized attributes/events causing memory exhaustion.
- Local port exposure to other network interfaces.
- Symlink/path traversal when writing evidence files.
- Corrupt evidence segments.
- Untrusted evidence bundles.
- Log injection and terminal escape sequences.
- Dependency compromise.
- Denial of service through event floods or pathological invariants.

## 15.2 Required controls

- Loopback-only binding by default.
- Strict payload and attribute limits.
- Redaction before queueing.
- No arbitrary object serialization.
- No dynamic code loading from evidence/config.
- File permissions restricted to current user.
- Atomic file creation and safe path resolution.
- Checksums and format validation.
- Rate limits on ingestion.
- Bounded queues and bounded analysis windows.
- Sanitized CLI output.
- Dependency scanning and SBOM.
- Security policy and vulnerability reporting process.

## 15.3 Invariant execution safety

Invariant code is application-supplied Java code and therefore runs in the application's process if registered in the starter. Treat it as trusted application code, not sandboxed plugin code.

Requirements:

- Invariants should be pure and fast.
- No blocking I/O.
- No remote calls.
- No mutation.
- Configurable execution timeout is not a reliable way to stop arbitrary Java code; do not promise sandboxing.
- Measure execution duration and report slow evaluators.
- In test mode, fail the test on evaluator exceptions if configured.
- In production-safe mode, isolate evaluator errors from application request handling and report them.

---

# 16. Error handling and operational resilience

## 16.1 Failure classes

Distinguish:

- Configuration error.
- Incompatible schema/version.
- OTLP ingestion error.
- Queue overflow.
- Storage write failure.
- Storage corruption.
- Invariant evaluator exception.
- Analysis timeout.
- Correlation ambiguity.
- Insufficient evidence.
- Engine unavailable.
- Export failure.

## 16.2 Fail-open behaviour

By default, DevScope must not bring down the application because its local engine or exporter failed.

Exceptions:
- In explicit test/CI strict mode, a developer may choose to fail a test when a required invariant cannot be evaluated.
- Never turn a production business transaction into a failure solely because DevScope cannot export telemetry.

## 16.3 Health signals

Expose bounded health counters:

- Events received.
- Events accepted.
- Events dropped.
- Queue depth/high-water mark.
- Export failures.
- Storage bytes used.
- Corrupt records recovered.
- Analyses completed.
- Invariant violations.
- Insufficient-evidence results.
- Evaluator failures.

Do not generate one log line per event. Rate-limit repetitive health warnings.

---

# 17. Testing strategy

Testing must validate the engine and its impact on the instrumented application. Unit tests alone are insufficient.

## 17.1 Test pyramid

### Unit tests
- Event validation.
- Attribute allowlists.
- Redaction and HMAC tokenization.
- Evidence completeness.
- Invariant predicates.
- Result state transitions.
- Correlation logic.
- Localization levels.
- Hypothesis evidence requirements.
- Segment encoding/decoding.
- Configuration validation.

### Component tests
- Bounded queue overflow.
- Export timeout/retry.
- OTLP mapping.
- Storage rotation.
- Crash recovery.
- Retention.
- CLI command behaviour.
- Spring auto-configuration conditions.
- Transaction commit/rollback callbacks.

### Integration tests
- Spring Boot sample app with HTTP + JDBC.
- Spring Boot sample app with Kafka.
- Transactional outbox flow.
- Redis integration where available.
- Existing OTel SDK coexistence.
- Engine unavailable during application load.
- Application shutdown during export.
- Mixed and incomplete trace contexts.

### End-to-end tests
- Start engine.
- Start sample application.
- Run a workflow.
- Verify evidence ingestion.
- Evaluate invariants.
- Verify report and evidence references.
- Export/import a bundle.
- Re-run analysis deterministically.

## 17.2 Required negative tests

- Missing trace ID.
- Missing transaction outcome.
- Duplicate event delivery.
- Out-of-order timestamps.
- Clock skew.
- Queue overflow.
- Corrupt/truncated segment.
- Engine stopped mid-request.
- Export endpoint occupied/unreachable.
- Invalid or oversized attributes.
- Malicious evidence bundle.
- HMAC key missing/rotated.
- Legitimate exception.
- Eventual consistency within grace period.
- Evidence window missing a required event.
- Contradictory evidence.
- Invariant throws.
- Slow invariant.
- Duplicate Kafka delivery.
- Consumer retry and dead-letter path.

## 17.3 Deterministic replay

Every bug report used to validate DevScope should be reducible to a sanitized evidence bundle and a deterministic replay test.

A replay test must preserve:
- Event identity.
- Ordering constraints.
- Correlation IDs.
- Invariant version.
- Evidence completeness.
- Expected result.
- Expected localization level.
- Expected abstention behaviour.

Do not rely on wall-clock sleeps for correctness tests. Use controllable clocks and explicit event ordering.

## 17.4 Test fixtures

Create a separate sample application, not hardcoded production-domain logic in the engine:

```text
samples/
  spring-boot-basic/
  spring-boot-jdbc/
  spring-boot-kafka-outbox/
  spring-boot-ride-lifecycle/
  spring-boot-stock-allocation/
```

The sample apps are validation fixtures. DevScope core must remain domain-agnostic.

---

# 18. Independent validation and benchmark programme

## 18.1 Research baseline to preserve

Prior challenge reports recorded:
- Challenge 03: synthetic deterministic rule cases and compression results; real-world accuracy unproven.
- Challenge 04: business invariant framing; efficacy not established.
- Challenge 05: limited Java/Node rule evaluation; synchronous collection caused 31.2%–251.3% median latency increases in the reported batches.
- Challenge 06: six incident analyses and the evidence-sufficiency problem.
- Challenge 07: T2C research reported 15/20 reproduced silent failures detected, with system-specific integration and variable overhead.
- Challenge 08: Saleor #19957 was assessed as a reproducible deterministic business-state inconsistency; human time savings and asynchronous collection overhead remain unproven.

These are prior report claims, not independently re-run results of the DevScope product.

## 18.2 First validation incident: Saleor #19957

Use this as a validation fixture only after independently re-checking the public issue, exact commit, reproduction, Django behaviour and fix history.

Expected invariant:

`Stock.quantity_allocated == SUM(Allocation.quantity_allocated)`

The test must distinguish:
- Invariant detection.
- Request/operation localization.
- SQL/ORM mechanism attribution.
- Correct abstention when SQL bind values or ORM batch multiplicity are withheld.

The expected result without distinguishing ORM evidence is: violation detected and operation localized; do not claim the duplicate-PK CASE mechanism is proven.

## 18.3 Cab Booking validation scenarios

Use the user's existing Java/Spring Boot Cab Booking system as a realistic multi-service testbed, without coupling product code to its domain.

Candidate scenarios:
- Ride reaches COMPLETED without RIDE_STARTED.
- Duplicate matching/assignment.
- Duplicate Kafka delivery.
- Outbox state says SENT but downstream processing is absent.
- State update committed but event publication failed.
- Redis driver claim conflicts with persisted ride assignment.
- Retry path produces duplicate side effect.
- Healthy cancellation and legitimate exceptional transitions.

For each scenario, document:
- Exact source commit.
- Reproduction steps.
- Expected business invariant.
- Healthy controls.
- Required evidence.
- Evidence deliberately withheld.
- Ground-truth mechanism.
- Expected detection/localization/abstention result.

## 18.4 Three-arm human study

Compare:

A. Standard developer workflow: IDE, logs, SQL and existing tests.
B. Existing observability workflow: same evidence plus Jaeger/Aspire trace view.
C. DevScope workflow: same underlying evidence plus invariant result, localization and explicit evidence gaps.

Controls:
- Same source commit and incident bundle.
- Same evidence available to each arm, except the presentation/analysis supplied by the tool.
- No fix/PR hints.
- Counterbalanced task order.
- Similar task difficulty.
- Record participant experience and familiarity.
- Independent adjudication of verified root cause.
- Separate time-to-first-valid-lead from time-to-verified-root-cause.

Measure:
- Violation detection accuracy.
- False positive rate on healthy controls.
- Localization accuracy.
- Top-1/Top-3 verified cause accuracy.
- Misattribution rate.
- Abstention accuracy.
- Time to first valid lead.
- Time to verified root cause.
- Number of irrelevant investigation steps.
- Setup time and instrumentation effort.
- Participant confidence calibration.

Do not claim statistically significant improvement unless the study is appropriately powered and analyzed.

## 18.5 Performance gates

Measure baseline and instrumented runs under identical workloads.

Required metrics:
- Throughput.
- p50/p95/p99 latency.
- CPU utilization.
- Heap and process RSS.
- Allocation rate and GC pauses.
- Queue depth.
- Event drop rate.
- Export delay.
- Engine memory and CPU.
- Disk write rate and retention.
- Shutdown flush duration.

Test:
- Idle.
- Normal load.
- Burst load.
- Sustained overload.
- Engine unavailable.
- Large trace.
- Many small traces.
- Kafka burst/retry.
- Database-heavy workload.

The proposed <3% p95/p99 application latency and <3% average CPU targets are gates to test, not facts. If the target fails, identify the cost centre and disable or redesign the responsible feature. Do not hide the result by averaging across quiet workloads.

---

# 19. Performance engineering rules

1. No unbounded queue, cache, map or retained trace.
2. No synchronous export on application request threads.
3. No database readback for every request.
4. No full payload capture by default.
5. No expensive stack trace capture on every event.
6. No repeated string formatting on the hot path if it can be deferred.
7. Avoid unnecessary object allocation; measure before optimizing.
8. Use bounded cardinality for metrics and attribute keys.
9. Apply backpressure/drop policy before memory pressure becomes dangerous.
10. Separate event capture cost from analysis cost.
11. Keep analysis off application threads.
12. Avoid global locks on high-volume capture paths.
13. Do not write a custom lock-free data structure without profiling evidence.
14. Profile with JFR and representative workloads.
15. Publish exact benchmark hardware, JDK, workload and configuration.

A microbenchmark of predicate evaluation does not establish end-to-end overhead. The whole pipeline must be measured.

---

# 20. Observability of DevScope itself

DevScope needs its own health diagnostics, but must avoid recursive telemetry loops.

Provide:
- Local status endpoint or CLI status.
- Bounded counters and gauges.
- Structured logs with redaction.
- Engine startup/recovery summary.
- Queue and export status.
- Storage health and usage.
- Analysis duration and outcome counts.

Do not export DevScope's own telemetry to itself by default. If an external OTel exporter is configured, it must be explicitly enabled.

---

# 21. Packaging, installation and release engineering

## 21.1 First distribution

- Publish Maven artifacts for the API and Spring Boot starter.
- Publish a local engine distribution and CLI for supported OS/architectures.
- Provide checksums and signed release metadata.
- Provide reproducible build instructions.
- Provide a sample application and a five-minute local quick start.
- No Docker requirement for the basic workflow.

## 21.2 CI pipeline

Every pull request should run:

1. Maven wrapper validation.
2. Formatting/style checks.
3. Compile with the declared Java release.
4. Unit tests.
5. Component tests.
6. Integration tests that do not require Docker.
7. Optional container-backed tests in a separate CI job.
8. Dependency vulnerability scan.
9. License inventory.
10. SBOM generation.
11. Package smoke test.
12. API compatibility check for released modules.

Release pipeline additionally:
- Build all supported artifacts.
- Generate checksums.
- Sign artifacts where release infrastructure supports it.
- Produce changelog.
- Verify clean install in a clean environment.
- Verify no network calls occur except explicitly configured local telemetry.
- Verify uninstall/removal instructions.

## 21.3 Semantic versioning

- `0.x`: APIs may change; clearly mark experimental contracts.
- `1.0`: stable public API, documented compatibility matrix and migration policy.
- Patch: bug/security fixes without intended API break.
- Minor: backwards-compatible functionality.
- Major: breaking API/schema changes with migration guidance.

Evidence schema versions and invariant versions must be managed separately from the product version.

---

# 22. Repository workflow and coding standards

## 22.1 Branch and commit workflow

Suggested branches:
- `main`: releasable.
- `feature/<short-name>`: focused work.
- `fix/<short-name>`: bug fix.
- `docs/<short-name>`: documentation.

Keep commits small and meaningful. One logical change per commit. Avoid committing generated logs, local evidence, secrets, build output or test database files.

## 22.2 Definition of done for every module

A module is not complete until it has:
- Defined responsibility and dependency boundary.
- Public API documentation where applicable.
- Unit tests for normal and failure paths.
- Input validation and bounded resource behaviour.
- Logging/redaction review.
- Compatibility tests.
- Performance impact assessment if on the capture path.
- README or module-level design note.
- No TODO standing in for required behaviour.
- No swallowed exceptions.
- No unbounded retry or queue.
- No unverified performance claims.

## 22.3 Code quality rules

- Prefer constructor injection.
- Keep controllers/CLI commands thin.
- Keep business predicates out of transport/storage layers.
- Keep transport mapping out of invariant implementations.
- Use immutable data structures for evidence snapshots.
- Avoid static mutable global state.
- Use explicit time abstractions for deterministic tests.
- Catch exceptions only where the component can add context or recover.
- Preserve the original cause when wrapping exceptions.
- Do not log raw payloads.
- Use structured error codes.
- Document thread-safety of every public concurrent type.

## 22.4 Pull request checklist

- [ ] Does this change preserve fail-open application behaviour?
- [ ] Are queues, buffers, retries and payload sizes bounded?
- [ ] Is any sensitive data captured or logged?
- [ ] Does the change preserve event identity and correlation?
- [ ] Are missing/dropped events represented?
- [ ] Can it create false confidence?
- [ ] Are healthy and legitimate-exception cases tested?
- [ ] Is abstention tested?
- [ ] Is performance impact measured if the hot path changes?
- [ ] Are docs and compatibility notes updated?
- [ ] Are dependency/license implications reviewed?

---

# 23. Implementation roadmap and mandatory gates

Build in this order. Do not skip gates because a later feature looks exciting.

## Phase 0 — Lock the engineering contract

**Deliverables**
- Exact compatibility matrix.
- ADRs approved.
- Threat model.
- Privacy/capture policy.
- Evidence schema v1 (initial canonical schema version `"1"`).
- Benchmark methodology.
- Public API draft.

**Gate**
- No unresolved contradiction about local operation, fail-open behaviour, data capture or module boundaries.

## Phase 1 — Domain-independent evidence core

Build:
- `devscope-api`
- `devscope-core`
- `devscope-evidence`

Implement:
- Immutable event types.
- Schema validation.
- Typed bounded attributes.
- Completeness metadata.
- Clock abstraction.
- Redaction/allowlist primitives.
- Stable IDs.
- Serialization limits.

Tests:
- Schema compatibility.
- Invalid input.
- Oversized payload.
- Missing IDs/timestamps.
- Redaction.
- Deterministic replay.

**Gate:** evidence can be normalized and replayed without losing identity, ordering constraints or completeness information.

## Phase 2 — Invariant engine without runtime instrumentation

Build (Stage 2 scope):
- `devscope-api` (public invariant contracts, zero evidence-module dependency)
- `devscope-invariants` (evaluator, registry, state-history view, completeness gate, causal ordering analyzer, and initial invariant families)

*(Note: `devscope-diagnostics` — localization, hypothesis ranking, and diagnostic report generation — is deferred to Stage 3.)*

Implement (pending Stage 2 architecture approval):
- Invariant API (`Invariant`, `InvariantRegistry`, `InvariantEvaluationContext`, `InvariantEvaluationResult`).
- Programmatic registry with `(id, version)` uniqueness validation.
- Normalized `StateHistoryView` preserving repeated operations and provenance.
- Scope-aware completeness gate and partial-order causal analyzer.
- Result statuses: `SATISFIED`, `VIOLATED`, `INCONCLUSIVE`, `CONTRADICTORY`, `NOT_EVALUATED` with `EvaluationReasonCode`.
- Initial five invariant families: `StateTransitionInvariant`, `RequiredPredecessorInvariant`, `CounterReconciliationInvariant`, `UniquenessInvariant`, `EventStateConsistencyInvariant`.
- Explicit evaluation time and deterministic replay support.

Use hand-authored and canonical JSON evidence fixtures first.

**Gate:** deterministic outputs; no false `SATISFIED` when required evidence is missing; scope-aware completeness; healthy controls, exceptions, contradictions, and evaluator-error isolation behave correctly.

## Phase 3 — Local storage and replay

Build:
- `devscope-storage`

Implement:
- Append-only segment writer/reader.
- Checksums.
- Rotation.
- Retention.
- Recovery after truncated write.
- Evidence bundle export/import.
- Storage quotas.

**Gate:** crash recovery and bounded disk usage pass; corrupted data is never silently accepted.

## Phase 4 — OTLP receiver and local engine

Build:
- `devscope-otlp`
- `devscope-engine`

Implement:
- Loopback-only listener.
- OTLP ingestion.
- OTel-to-canonical mapping.
- Input limits.
- Service identity.
- Trace/span relationships.
- Queue and analysis-window limits.
- Local health status.

**Gate:** standard OTel traces are ingested without requiring a custom exporter; unsupported fields are visible; engine remains bounded under overload.

## Phase 5 — Spring Boot starter and explicit hooks

Build:
- `devscope-spring-boot-autoconfigure`
- `devscope-spring-boot-starter`

Implement:
- Conditional auto-configuration.
- Existing OTel SDK coexistence.
- Async bounded export.
- Explicit state-change API.
- Invariant registration.
- Transaction lifecycle hooks.
- Fail-open behaviour.
- Starter configuration validation.

**Gate:** engine outage does not block application requests; no second global OTel SDK is accidentally installed; no synchronous database readback is performed.

## Phase 6 — Java integration adapters

Implement in order:
1. HTTP.
2. JDBC.
3. Spring transaction.
4. Kafka.
5. Redis.
6. Hibernate/JPA only if justified.

Each adapter requires:
- Supported version matrix.
- Normal and failure tests.
- Correlation tests.
- Privacy review.
- Performance benchmark.
- Graceful disable switch.

**Gate:** each adapter provides measurable value beyond generic spans and does not violate overhead or privacy constraints.

## Phase 7 — CLI and developer workflow

Build:
- `devscope-cli`

Implement:
- init/config validate.
- engine start/status/stop.
- analyze.
- report list/show.
- evidence inspect/export.
- doctor.

**Gate:** a new developer can install, instrument a sample app, reproduce a known scenario and inspect a report without Docker or a cloud account.

## Phase 8 — First real incident validation

Validate:
- Saleor #19957 as an external Python incident bundle/research fixture, not as proof of Java adapter support.
- Java Cab Booking lifecycle and messaging scenarios.
- Healthy and legitimate-exception controls.
- Evidence-withheld variants.

**Gate:** detection, localization, causal attribution and abstention are scored separately. No mechanism is claimed without distinguishing evidence.

## Phase 9 — Performance and human validation

Run:
- Baseline/instrumented workload matrix.
- Engine resource measurements.
- Failure isolation tests.
- Human comparison against ordinary workflow and existing trace viewer.
- Setup/maintenance effort assessment.

**Gate:** publish measured results. If targets fail, narrow collection mode or redesign before release.

## Phase 10 — Public alpha

Release only when:
- Security/privacy documentation exists.
- Compatibility matrix is honest.
- Installation/uninstallation works.
- No Docker/cloud is required for the basic workflow.
- Evidence export is explicit and redacted.
- Reports show evidence gaps.
- Known limitations are visible.
- CI/release pipeline is reproducible.

## Phase 11 — IntelliJ integration

Only after CLI/report API stabilizes:
- Display reports.
- Navigate to verified source symbols.
- Open configured trace viewer.
- Suggest breakpoint locations.
- Preserve local-only workflow.

Do not let IDE development delay proving the correctness engine.

---

# 24. First concrete coding tasks

The first coding session should not start with Spring auto-configuration, Kafka hooks or a UI.

Create the repository and complete these tasks in order:

1. Create the Maven parent and wrapper.
2. Add `devscope-api`, `devscope-core` and `devscope-evidence`.
3. Add Java 21 compiler configuration and reproducible plugin versions.
4. Define `EvidenceEvent`, `EvidenceCompleteness`, `EvidenceOrigin`, `EventType` and `Outcome`.
5. Define strict attribute types and size limits.
6. Add a clock abstraction and ID generator.
7. Add a redaction/allowlist policy interface.
8. Write unit tests for every schema and validation rule.
9. Add a deterministic JSON/protobuf fixture format for tests.
10. Add `docs/architecture/evidence-model.md`.
11. Run the full build from a clean checkout.
12. Review module dependencies before adding the invariant engine.

Do not add a Spring Boot dependency to the evidence core. Do not add a database dependency. Do not add Kafka/Redis integrations. Do not build the IDE plugin.

## 24.1 First package layout

```text
devscope-api/src/main/java/io/devscope/api/
  invariant/
  evidence/
  configuration/
  result/

devscope-core/src/main/java/io/devscope/core/
  id/
  time/
  validation/
  privacy/
  concurrency/

devscope-evidence/src/main/java/io/devscope/evidence/
  model/
  schema/
  codec/
  completeness/
  mapping/
```

Keep packages small and cohesive. Do not create empty packages for hypothetical future features.

## 24.2 First acceptance test

Create a fixture containing:
- One HTTP server span.
- One service operation event.
- One transaction begin.
- One DB operation.
- One transaction commit.
- One domain state-change event.
- One invariant result.

Then verify:
- IDs and parent links survive serialization.
- Event ordering constraints survive replay.
- Sensitive attributes are removed/tokenized before persistence.
- Missing transaction outcome produces incomplete evidence.
- A repeated event is not silently deduplicated.
- A malformed event is rejected with a structured error.
- Replaying the same bundle produces the same normalized evidence.

---

# 25. Open decisions that must be closed before their phase

These are genuine engineering gaps, not details to guess.

| Decision | Why it matters | Required experiment / resolution |
|---|---|---|
| Exact Spring Boot baseline | Auto-configuration and instrumentation compatibility | Pin one Boot 3.x baseline and test a second supported line before claiming it |
| OTLP transport | CPU, memory, reliability and operational friction | Benchmark OTLP/gRPC vs OTLP/HTTP locally |
| Starter-to-engine delivery | Application overhead and fail-open semantics | Measure standard OTel batch exporter with bounded queue and engine outage |
| Queue implementation | Latency, allocation and drops | Compare standard batch processor, bounded queue and ring buffer |
| Evidence segment encoding | Recovery, speed and compatibility | Compare Protobuf envelope vs length-prefixed JSON/CBOR/Protobuf |
| Local index | Query speed vs disk/RAM | Begin with minimal index; add SQLite only with measured need |
| Invariant boundary API | Developer friction and correctness boundary | Prototype one state-transition and one reconciliation invariant |
| Transaction integration | Commit/rollback correctness | Test Spring transaction propagation and rollback cases |
| SQL fingerprinting | Localization value vs privacy | Verify no literals/bind values leak |
| Kafka correlation | Async causality | Test trace propagation, retries, redelivery and DLT |
| Source mapping | Build identity and exact source location | Require build SHA and test class/method mapping |
| Production capture mode | Overhead and privacy | Benchmark and threat-review before enabling |
| Retention defaults | Evidence usefulness vs disk use | Measure real trace sizes and set bounded defaults |
| Report confidence | Avoid false certainty | Use categorical evidence-backed levels until calibrated |

No open decision should be “resolved” by silently hardcoding a guess. Record the decision, experiment, outcome and rationale in an ADR.

---

# 26. Risks and explicit non-goals

## 26.1 Technical risks

- Required business state may not be observable without custom hooks.
- Generic OTel spans do not provide database row values or aggregate invariants.
- Async context may be lost across executors or message boundaries.
- Clock skew can make timestamp ordering misleading.
- Bounded buffers can drop precisely the event needed to diagnose a transient race.
- Instrumentation can change timing and mask or create race behaviour.
- Framework-internal bugs may only be localizable, not mechanistically diagnosed.
- Developer-authored invariants may drift from actual business policy.
- Existing tests may omit the very assertion needed to detect a bug.
- A local engine plus application starter may exceed the resource target in some workloads.

## 26.2 Product risks

- Developers may not want to maintain another tool or invariant set.
- Existing trace viewers may be sufficient for many incidents.
- A CLI may not fit the daily workflow without IDE integration.
- A local-only model may be less useful for distributed production deployments unless evidence can be safely exported.
- A narrow correctness layer may have a smaller addressable use case than broad observability.

## 26.3 Explicit non-goals

DevScope will not:
- Fix code.
- Automatically mutate business state.
- Replace application tests.
- Replace distributed tracing.
- Guarantee detection of every silent failure.
- Guarantee detection of unobserved concurrency races.
- Infer business semantics from arbitrary payloads.
- Upload evidence automatically.
- Require AI to diagnose.
- Claim exact root cause without evidence.

---

# 27. Definition of production readiness

DevScope is not production-ready merely because it builds or works on the Cab Booking project.

A release candidate must satisfy all applicable items:

### Correctness
- [ ] Evidence schema is versioned and validated.
- [ ] Deterministic replay works.
- [ ] Invariant result states are distinct.
- [ ] Missing evidence never becomes PASS.
- [ ] Healthy controls and legitimate exceptions pass.
- [ ] Duplicate and out-of-order events are handled.
- [ ] Localization level is explicit.
- [ ] Root-cause claims require distinguishing evidence.

### Reliability
- [ ] Application remains operational when engine is down.
- [ ] All queues and buffers are bounded.
- [ ] Export retries are bounded.
- [ ] Storage recovery is tested.
- [ ] Corrupt evidence is quarantined.
- [ ] Shutdown has a deadline.
- [ ] Disk retention is enforced.

### Security and privacy
- [ ] Loopback-only default.
- [ ] Redaction occurs before queueing.
- [ ] No credentials or raw payloads by default.
- [ ] Evidence export is explicit.
- [ ] Local files have restrictive permissions.
- [ ] Malformed bundles are safely rejected.
- [ ] SBOM and dependency scan are produced.

### Performance
- [ ] Baseline methodology is documented.
- [ ] p50/p95/p99 latency is measured.
- [ ] CPU/RSS/heap/GC are measured.
- [ ] Queue overflow and event drops are measured.
- [ ] Engine resource use is measured separately.
- [ ] Overload and engine-outage behaviour are measured.
- [ ] Claims match actual tested configurations.

### Developer experience
- [ ] Installation works on a clean machine.
- [ ] No Docker/cloud required for basic workflow.
- [ ] Configuration errors are actionable.
- [ ] `doctor` identifies common setup failures.
- [ ] Reports show evidence and missing data.
- [ ] Existing trace viewer can be used.
- [ ] Uninstall and data deletion are documented.

### Project health
- [ ] CI is green from a clean checkout.
- [ ] Public APIs and evidence schema are documented.
- [ ] Compatibility matrix is accurate.
- [ ] License and dependency policy is documented.
- [ ] Security reporting process exists.
- [ ] Changelog and migration notes exist.
- [ ] No known critical vulnerability remains unresolved.

---

# Appendix A — Example diagnostic report contract

A report should be machine-readable and human-readable. The following is illustrative:

```json
{
  "reportSchemaVersion": "1.0",
  "reportId": "local-generated-id",
  "createdAt": "2026-12-09T10:00:00Z",
  "service": "ride-service",
  "invariant": {
    "id": "ride.lifecycle.completed-requires-started",
    "version": "1.0.0",
    "result": "VIOLATED",
    "description": "A completed ride must have previously reached RIDE_STARTED."
  },
  "scope": {
    "entityType": "ride",
    "entityToken": "hmac:...",
    "traceId": "...",
    "transactionId": "..."
  },
  "localization": {
    "level": "L3_OPERATION",
    "operation": "RideService.completeRide",
    "sourceMapping": "UNAVAILABLE"
  },
  "mechanism": {
    "status": "INCONCLUSIVE",
    "statement": "The captured state transition violates the lifecycle invariant. The evidence does not establish why the required predecessor transition is absent."
  },
  "evidence": {
    "supportingEventIds": ["..."],
    "contradictingEventIds": [],
    "missing": ["complete ride lifecycle history"],
    "droppedEventCount": 0,
    "samplingApplied": false
  },
  "nextInvestigation": [
    "Inspect the code path that persists the COMPLETED transition.",
    "Verify whether RIDE_STARTED was emitted and whether its evidence was captured."
  ]
}
```

The report must not contain raw secrets or unredacted identifiers. A report should preserve the exact invariant version and evidence references used for the conclusion.

# Appendix B — Saleor #19957 expected diagnostic behaviour

This incident is a useful design test because it separates four capabilities.

| Available evidence | Expected DevScope result |
|---|---|
| Only HTTP 200 | No business correctness conclusion |
| HTTP/SQL spans plus post-commit stock/allocation values | Detect invariant violation; associate it with the request/transaction |
| Above plus function-level `deallocate_stock` span | Improve operation localization |
| Above plus safe ORM batch multiplicity or SQL CASE branch evidence | May support duplicate-key bulk-update mechanism |
| Missing allocation aggregate or incomplete state snapshot | `INCONCLUSIVE`; do not report `SATISFIED` |
| Healthy single-line or multi-warehouse control | No violation when the invariant is satisfied |

This behaviour must be encoded in tests before the diagnostic is described as correct.

# Appendix C — Glossary

- **Evidence:** An observed event or state fact with provenance and completeness metadata.
- **Invariant:** A predicate describing a condition that must hold within a defined scope and consistency boundary.
- **Violation:** A proven failure of an invariant given all required evidence.
- **Localization:** Association of a violation with a request, transaction, message or operation.
- **Mechanism:** The technical behaviour that explains how the violation occurred.
- **Abstention:** Explicitly declining to make a conclusion because evidence is insufficient or contradictory.
- **Evidence completeness:** Metadata describing missing, sampled, dropped, unsupported or uncertain evidence.
- **OTLP:** OpenTelemetry Protocol used to transport telemetry.
- **Fail-open:** DevScope failure does not prevent the application from serving business traffic.
- **Reconciliation:** A process comparing independently stored representations to detect divergence.
- **Grace window:** A declared time period during which a temporarily inconsistent state is legitimate.
- **Source mapping:** Mapping runtime operation metadata to a verified source symbol in the matching build.

---

**Final engineering instruction:** Build the evidence contract and deterministic invariant engine first. Prove them with replayable fixtures. Then add the local engine, OTLP ingestion and Spring Boot starter. Only after the end-to-end path works should you add JDBC, Kafka, Redis and IDE integrations. The product's credibility depends on evidence quality, honest abstention, privacy and measured overhead—not on the number of integrations or features.
