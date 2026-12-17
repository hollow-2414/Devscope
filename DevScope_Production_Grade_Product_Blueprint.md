# DevScope

## Production-Grade Product Definition, Architecture & Implementation Blueprint

**Document status:** Foundational product specification\
**Version:** 1.0\
**Date:** 9 December 2026\
**Initial stack:** Java / Spring Boot\
**Architecture direction:** Local-first runtime correctness and
diagnostic intelligence layer with optional OpenTelemetry interoperability\
**Implementation status:** Current runtime direction is accepted in ADR-002; this document's unimplemented alternatives and validation gates remain historical proposal material.

> **Current architecture decision:** The accepted current direction is the constrained hybrid recorded in [ADR-002](docs/adr/ADR-002-constrained-hybrid-runtime-architecture.md). The implemented and supported path is an in-process Spring Boot starter with bounded asynchronous capture, local persistence/replay, explicit invariant evaluation and deterministic diagnostic projection. OpenTelemetry/OTLP remains optional interoperability work. A daemon, sidecar, universal Java agent and public plugin ecosystem are not required or authorized by this decision. The topology diagrams and phased alternatives below are retained as historical proposal material and must not override ADR-002.

------------------------------------------------------------------------

# 1. Purpose of This Document

This document is the foundational specification for creating DevScope.
It consolidates the research and decisions from Research Challenges
03--08, records the product boundaries, identifies unresolved
assumptions, and defines a staged path from validation to a
production-quality first release.

It is deliberately more than a feature list. It defines:

-   What DevScope is and is not.
-   The specific developer problem it intends to solve.
-   The first supported technology stack.
-   The evidence model and diagnostic boundaries.
-   The architecture and component responsibilities.
-   How business invariants are discovered, defined, evaluated and
    maintained.
-   How runtime evidence is collected without creating unacceptable
    overhead.
-   How DevScope handles uncertainty, missing evidence, privacy and
    sensitive data.
-   How the product will be tested, benchmarked, secured, packaged and
    released.
-   What must be proven before each implementation stage is allowed to
    proceed.

**Important:** A production-grade plan does not turn unvalidated
research hypotheses into facts. Every capability below is labelled
conceptually as an established requirement, a proposed design, or an
assumption requiring measurement. No performance, accuracy or adoption
target should be advertised until it has been demonstrated
independently.

------------------------------------------------------------------------

# 2. Executive Product Definition

## 2.1 One-sentence definition

**DevScope is a local-first runtime correctness and diagnostic
intelligence layer for Java applications that uses runtime evidence and
business invariants to detect silent incorrect behaviour, correlate it
to the responsible execution, and guide developers to the smallest
relevant area of code to investigate.**

## 2.2 The problem

Developers often have to investigate an application by manually
correlating:

-   Application logs.
-   Distributed traces.
-   SQL queries and database state.
-   Kafka messages and consumer activity.
-   Redis operations.
-   Exceptions and retry behaviour.
-   Source code and debugger state.
-   Business rules that may not be represented in technical error
    signals.

Existing observability tools are valuable at showing what happened at
instrumented boundaries. They do not automatically know whether the
resulting business state is correct.

A request can return HTTP 200, a database transaction can commit, a
Kafka message can be acknowledged, and no exception can be
raised---while the application still produces an invalid business
outcome.

Example:

A ride is marked `COMPLETED` without ever reaching `RIDE_STARTED`. The
system may be technically healthy while violating its business
lifecycle.

Another example from the Saleor issue researched in Challenge 08:

-   Two order lines refer to the same product variant and stock record.
-   Allocation rows are deleted.
-   The denormalized `Stock.quantity_allocated` value is decremented
    only once.
-   The application path completes without an ordinary request error.
-   A later reconciliation task identifies the mismatch.

This illustrates the product opportunity: detect a meaningful
correctness violation and connect it to the execution that introduced
it.

## 2.3 The intended outcome

DevScope should reduce the amount of manual searching required to
answer:

1.  **What is wrong?** Which technical or business rule failed?
2.  **Where did it become wrong?** Which request, transaction, message,
    operation or state transition is associated with the violation?
3.  **What evidence supports that conclusion?**
4.  **What is the smallest relevant code area to inspect next?**
5.  **What cannot be concluded because the necessary evidence was not
    captured?**

DevScope does not need to prove every framework-internal mechanism to be
useful. It must accurately distinguish a detected violation, a localized
operation, a supported mechanism and an unproven hypothesis.

------------------------------------------------------------------------

# 3. Product Principles and Non-Negotiable Constraints

## 3.1 Local-first and free

The core product must be usable without:

-   Paid API calls.
-   Usage-based external services.
-   Mandatory cloud accounts.
-   Mandatory hosted telemetry.
-   A paid AI model.
-   Sending application data to a third party.

The core diagnostic path must work locally. Optional integrations may
exist later, but they must not be required for core functionality or
create undisclosed usage costs.

Use open-source dependencies with licenses compatible with the project's
distribution model. Maintain a software bill of materials (SBOM),
license inventory and dependency review process.

Free software does not mean zero resource usage. CPU, memory, storage,
installation complexity and operational friction must be measured and
communicated honestly.

## 3.2 Lightweight by design

The product must not become another heavy observability stack.

Design requirements:

-   No mandatory Docker for the basic developer workflow.
-   No mandatory external database server.
-   No mandatory background network traffic.
-   Bounded in-memory evidence buffers.
-   Selective collection rather than indiscriminate capture.
-   Cheap event recording on the application path.
-   More expensive analysis only when required.
-   Bounded storage and explicit retention.
-   Backpressure handling and visible evidence-loss reporting.
-   No synchronous database readback on every application operation.
-   No unbounded queues, caches, trace buffers or diagnostic payloads.

The following are **proposed acceptance targets**, not demonstrated
capabilities:

  ------------------------------------------------------------------------
  Metric                              Initial target Measurement
                                                     requirement
  --------------------- ---------------------------- ---------------------
  Idle memory             Under 100 MB for the local Measure with
                              DevScope process, if a realistic idle
                        separate process is required workload

  Active memory                 Under 200 MB for the Include peak and
                           DevScope component, where retained-buffer
                                           practical memory

  Average CPU overhead       Under 3% in the defined Compare against
                                           benchmark identical baseline
                                                     workload

  p95/p99 application                Under 3% target Report both absolute
  latency overhead                                   and percentage deltas

  Background network                 Zero by default Verify with network
  traffic                                            observation

  Basic installation            No Docker dependency Test on a clean
                                                     developer machine

  Evidence buffer                   Strictly bounded Test sustained
                                                     overload and
                                                     dropped-event
                                                     behaviour
  ------------------------------------------------------------------------

These targets may prove too aggressive for some collection modes. Do not
silently weaken them. If a target cannot be met, identify the specific
capability causing the cost and make it optional, sampled, on-demand or
unavailable in the lightweight mode.

## 3.3 Deterministic core; AI is not a dependency

The core diagnostic engine should be deterministic and explainable:

-   Same normalized evidence and same rule version should produce the
    same result.
-   Every conclusion should point to the evidence and rule that produced
    it.
-   No mandatory generative AI or external inference.
-   No fabricated root causes.
-   No confidence score without a defined and testable meaning.
-   No automatic code modification or bug fixing.

Optional future integrations must never change the deterministic core's
evidence or silently promote an unverified hypothesis to a fact.

## 3.4 Evidence before conclusions

DevScope must preserve the identity, ordering, timestamps, causal links
and distinguishing attributes needed to reconstruct execution.

Do not discard evidence simply because events appear repetitive.
Repeated operations may be essential to proving duplicate processing,
retry amplification, repeated state mutation or concurrency behaviour.

Any compression or aggregation must preserve the properties required by
the rules that consume the evidence. It must be reversible where the
product claims lossless reconstruction.

## 3.5 Diagnostic honesty

Every diagnostic must distinguish:

-   Observed fact.
-   Detected invariant violation.
-   Localized operation.
-   Supported mechanism.
-   Candidate explanation.
-   Unknown or unobservable cause.

DevScope must abstain when evidence is missing, contradictory,
incomplete or insufficient to distinguish competing explanations.

------------------------------------------------------------------------

# 4. Product Scope

## 4.1 Initial supported stack

The first release targets one ecosystem:

**Java applications, with Spring Boot as the primary framework.**

Initial environment:

-   Java 21 as the preferred baseline unless compatibility testing
    justifies another supported LTS release.
-   Spring Boot applications.
-   OpenTelemetry Java APIs and instrumentation.
-   JDBC and common relational database access.
-   Hibernate/JPA where reliable instrumentation is feasible.
-   HTTP and messaging boundaries.
-   Kafka as an important asynchronous integration.
-   Redis as an important state and coordination integration.
-   MySQL and PostgreSQL as initial database targets.

The exact supported versions must be selected and pinned in the
compatibility matrix before implementation. Do not claim compatibility
with every Java or Spring Boot version.

## 4.2 Primary validation application

The existing Cab Booking / Rideshare microservices project is the
primary development and validation testbed.

It provides realistic boundaries across:

-   Ride service.
-   Matching service.
-   Location service.
-   Authentication service.
-   MySQL persistence.
-   Kafka events and consumer groups.
-   Redis GEO state and driver claims.
-   OpenFeign service calls.
-   JWT-based service authentication.
-   Transactional outbox and retry paths.
-   Resilience and circuit-breaker behaviour.
-   Ride lifecycle state transitions.

It is a testbed, not the product's domain model. DevScope must not
contain hardcoded ride, driver, payment or booking concepts.

Use the Cab Booking system to validate general mechanisms such as:

-   Illegal state transitions.
-   Duplicate message processing.
-   Missing or broken correlation.
-   Incorrect transaction outcomes.
-   Outbox delivery inconsistencies.
-   State changes that do not match their domain events.
-   A ride reaching `COMPLETED` without first reaching `RIDE_STARTED`.
-   A driver being assigned to multiple active rides, if the domain
    invariant explicitly defines that as invalid.
-   A successful HTTP or Kafka operation that still results in an
    invalid business state.

## 4.3 In scope for the first product stages

1.  Java/Spring Boot runtime evidence ingestion.
2.  OpenTelemetry interoperability.
3.  Normalized evidence model.
4.  Correlation across HTTP, database and supported messaging
    boundaries.
5.  Explicit business-invariant evaluation.
6.  Detection of selected technical failure patterns where evidence is
    sufficient.
7.  Operation and transaction localization.
8.  Evidence-backed diagnostic reports.
9.  Abstention and evidence-completeness handling.
10. Local storage and privacy controls.
11. CLI-first developer workflow.
12. Later, IDE integration using the same stable diagnostic interface.

## 4.4 Out of scope for the first release

-   Python, Node.js, Go, C#, C++ and other runtime adapters.
-   A full observability backend or trace-storage replacement.
-   A general-purpose dashboard competing with Jaeger, SigNoz or
    Grafana.
-   Automatic code fixes.
-   AI-generated debugging conclusions.
-   Production remote-control or live code modification.
-   A proprietary mandatory invariant DSL.
-   Kubernetes-wide eBPF instrumentation.
-   Full heap-dump analysis.
-   Universal race-condition detection.
-   Guaranteed identification of framework-internal root causes.
-   Mandatory cloud services or hosted accounts.

------------------------------------------------------------------------

# 5. Research Findings and Their Limits

This section records what the previous challenges established and what
they did not establish.

## 5.1 Challenge 03 --- deterministic technical diagnosis feasibility

Reported experiment:

-   40 synthetic cases.
-   10 supported explanations.
-   30 abstentions.
-   0 incorrect confirmations.
-   Approximately 0.799 microseconds median rule-evaluation time.
-   Evidence compression from 8,859 to 1,249 bytes, approximately 85.90%
    reduction, with full reconstruction reported.

Interpretation:

-   A deterministic rule-evaluation framework is feasible in principle.
-   Abstention can be implemented as a first-class result.
-   Evidence compression may be useful.

Limitations:

-   The synthetic cases were derived from the same rule definitions.
-   This creates circularity and does not establish real-world accuracy.
-   Rule-evaluation microbenchmarks do not measure total application
    overhead.
-   Compression results do not establish that all future evidence types
    can be compressed safely.

Required follow-up:

-   Independent incident corpus.
-   Blind ground truth.
-   Healthy controls.
-   Contradictory and under-instrumented cases.
-   End-to-end performance measurements.

## 5.2 Challenge 04 --- runtime business correctness

Key finding:

Technical success does not imply business correctness.

Examples include:

-   Ride lifecycle transitions that skip required states.
-   Payment completion without the corresponding inventory change.
-   Duplicate assignment.
-   Incorrect denormalized counters.
-   Cross-service state divergence.

Developer-defined invariants were identified as the safest initial
oracle.

Limitations:

-   Invariant authoring and maintenance burden are not solved.
-   Eventual consistency can create legitimate temporary differences.
-   Detection does not automatically identify the code-level cause.

## 5.3 Challenge 05 --- portability and collection overhead

Reported limited cross-technology declared-rule evaluation:

-   Java/Spring Boot and Node.js.
-   8/9 business violations detected.
-   2/2 technical failures detected.
-   5/7 healthy runs accepted.

Synchronous collection caused reported median latency increases of
31.2%--251.3% across four batches.

Interpretation:

-   The experiment demonstrates limited feasibility of a normalized
    rule-evaluation concept.
-   The synchronous collection design is unacceptable for the proposed
    lightweight product.

Required architectural response:

-   No synchronous database readback per operation.
-   Bounded event capture.
-   Selective instrumentation.
-   Deferred evaluation.
-   Explicit backpressure and evidence-loss semantics.
-   Rebenchmark the redesigned collector; do not infer that asynchronous
    collection automatically meets the budget.

## 5.4 Challenge 06 --- incident diversity and product direction

The report examined six incidents:

-   Saleor stock allocation inconsistency.
-   Medusa workflow/checkpoint race.
-   Medusa inventory/location behaviour.
-   Cloudflare November 2025 outage.
-   OpenAI March 2023 Redis cancellation race.
-   Knight Capital deployment/configuration failure.

Important lessons:

-   Similar symptoms can have different causes.
-   Some failures can be localized to an operation without proving the
    underlying mechanism.
-   Some transient races cannot be reconstructed if the relevant
    evidence was never captured.
-   Privacy, redaction and evidence completeness are central.
-   A bounded ring buffer is a hypothesis requiring measurement, not a
    proven solution.

The report recommended a narrower runtime correctness engine rather than
a broad standalone root-cause product.

## 5.5 Challenge 07 --- competitive differentiation and adoption

T2C (OSDI 2025) is an important academic reference. The research report
described it as deriving runtime semantic checkers from existing tests
using static and dynamic analysis.

Reported T2C results:

-   15 of 20 reproduced silent semantic failures detected.
-   Median detection time around 0.188 seconds.
-   Throughput overhead varied from 1.4% to 9.1% across the four
    evaluated systems.
-   Memory increase was reported below 6%.
-   Five failures were missed due to missing or unsuitable test coverage
    and assertions.
-   System-specific integration and long offline validation were
    required.

Implications:

-   Existing tests can be a useful source of runtime semantics.
-   Test-derived checks are limited by what tests actually assert.
-   A low average overhead does not imply every workload meets
    DevScope's proposed target.
-   T2C is a meaningful baseline, not evidence that DevScope itself
    achieves similar results.

The report identified a possible gap around business-invariant
evaluation and operation localization using existing telemetry. The gap
is a hypothesis until a fair comparison proves value.

## 5.6 Challenge 08 --- Saleor incident feasibility

The Saleor issue `saleor/saleor#19957` was assessed as a suitable first
incident.

Reported mechanism:

-   Multiple allocation rows for the same stock record produce repeated
    Python objects for that stock.
-   A bulk update constructs SQL `CASE` branches for the same primary
    key.
-   Only the first matching branch is applied for that row.
-   The denormalized stock allocation count is decremented only once,
    despite multiple allocation rows being deleted.
-   A reconciliation task later detects the mismatch.

The relevant business invariant is:

`Stock.quantity_allocated == SUM(Allocation.quantity_allocated)` for the
relevant stock record and defined consistency boundary.

The report identified that standard OpenTelemetry spans do not, by
themselves, provide database row values or prove the duplicate ORM batch
input. Custom invariant evaluation and additional ORM/SQL evidence would
be required.

Final Challenge 08 decision: **further validation, not implementation
approval.**

Caveat: The incident details in this document summarize prior research
reports. Before using the incident as a public benchmark or making
external claims, independently re-check the original issue, exact source
commits, reproduction steps, Django behaviour and fix history.

------------------------------------------------------------------------

# 6. Product Capability Model

DevScope should implement capabilities in layers. Each layer must have
its own evidence and validation criteria.

## 6.1 Level 1 --- Evidence ingestion

Collect or receive:

-   Trace and span identifiers.
-   Parent-child relationships.
-   Timestamps and duration.
-   Service and operation names.
-   Request/message correlation metadata.
-   Database operation metadata where available.
-   Transaction outcome where available.
-   Selected domain identifiers, only when explicitly allowed.
-   Selected before/after scalar state changes, only when safely
    captured.
-   Instrumentation source and version.
-   Evidence completeness and loss metadata.

Do not collect arbitrary request bodies, SQL bind values, secrets or
personal data by default.

## 6.2 Level 2 --- Evidence normalization

Convert supported inputs into a stable internal schema.

Normalization must preserve:

-   Original event identity.
-   Original timestamp and clock source.
-   Source service and instrumentation.
-   Trace/span parentage.
-   Correlation identifiers.
-   Operation type.
-   Outcome.
-   Relevant attributes.
-   Missing-field markers.
-   Sampling status.
-   Drop/overflow indicators.

Never silently fabricate missing timestamps, IDs, transaction boundaries
or parent relationships.

## 6.3 Level 3 --- Business-invariant evaluation

Evaluate explicit predicates over evidence.

Initial invariant families:

1.  State-machine transition rules.
2.  Required predecessor-state rules.
3.  Uniqueness and exclusivity rules.
4.  Counter/reconciliation rules.
5.  Event-to-state consistency.
6.  Transaction outcome consistency.
7.  Idempotency and duplicate-processing rules.
8.  Cross-service lifecycle consistency with explicitly defined timing
    windows.

Example:

`COMPLETED` is valid only if the same ride previously reached
`RIDE_STARTED`, unless an explicitly defined exceptional transition
applies.

Example:

A stock's allocated quantity equals the sum of allocation quantities for
that stock at the defined consistency boundary.

Every invariant must define:

-   Identity/scope.
-   Predicate (pure evaluation producing `SATISFIED`, `VIOLATED`,
    `INCONCLUSIVE`, `CONTRADICTORY`, or `NOT_EVALUATED` with a reason
    code).
-   Required evidence and completeness conditions.
-   Evaluation boundary (`IMMEDIATE_EVENT`, `TRANSACTION_COMMIT`,
    `GRACE_WINDOW`, `BUNDLE_WINDOW`).
-   Allowed exceptions.
-   Eventual-consistency window and time basis, if applicable.
-   Version (tracked independently of product and evidence schema
    versions).
-   Owner or source.
-   Failure severity (`INFO`, `WARNING`, `ERROR`, `CRITICAL`).
-   Remediation guidance, if known.
-   Allowed environments (e.g. `TEST`, `STAGING`, `PRODUCTION_SAFE`).

## 6.4 Level 4 --- Operation localization

When a violation is detected, identify the smallest execution unit
supported by the evidence:

-   Service.
-   Request or message.
-   Trace.
-   Transaction.
-   Span.
-   Database operation.
-   Domain operation.
-   Source method, if reliable mapping exists.

Do not label the first observed symptom as the root cause.

A localization result must say exactly what is known. Example:

> The stock allocation invariant was violated after the order
> fulfillment transaction. The available evidence localizes the state
> change to the stock update operation. ORM batch inputs were not
> captured, so the duplicate-primary-key CASE mechanism cannot be
> confirmed.

## 6.5 Level 5 --- Mechanism and hypothesis analysis

The engine may evaluate deterministic patterns when evidence supports
them.

Every hypothesis must include:

-   Hypothesis identifier and version.
-   Supporting evidence IDs.
-   Contradicting evidence IDs.
-   Missing evidence.
-   Preconditions.
-   Confidence category.
-   Explanation of why the hypothesis is applicable.
-   Explicit distinction between candidate and confirmed mechanism.

Initial categories:

-   `CONFIRMED`: directly established by sufficient evidence and a
    validated rule.
-   `SUPPORTED`: strong evidence supports the explanation, but a
    necessary causal link is not fully proven.
-   `CANDIDATE`: plausible explanation requiring developer verification.
-   `INCONCLUSIVE`: evidence is insufficient or contradictory.
-   `NOT_APPLICABLE`: required preconditions are not met.

Avoid arbitrary numeric confidence percentages until they have been
calibrated against a labelled benchmark.

## 6.6 Level 6 --- Developer guidance

The report should help the developer decide what to inspect next:

-   Relevant service and operation.
-   Relevant trace and transaction.
-   Relevant database record or message identifier, safely redacted.
-   Relevant source class/method if mapping is verified.
-   Suggested breakpoint or source inspection location.
-   Missing evidence needed to distinguish candidate explanations.

This is guidance, not automatic fixing. DevScope must not modify
application code.

------------------------------------------------------------------------

# 7. Architecture

## 7.1 Architectural objective

Separate the runtime collection mechanism from the diagnostic engine and
user interface.

The diagnostic core must not depend on Spring Boot internals. Spring
Boot support belongs in adapters.

## 7.2 Proposed high-level architecture

``` text
                JAVA / SPRING BOOT APPLICATION
 ┌─────────────────────────────────────────────────────────┐
 │                                                         │
 │  OpenTelemetry SDK / Agent / Existing Instrumentation   │
 │       │             │             │                     │
 │      HTTP          JDBC          Kafka                  │
 │       │             │             │                     │
 │       └─────────────┴─────────────┘                     │
 │                     │                                   │
 │       Optional, selective DevScope hooks                │
 │       - invariant boundary hooks                         │
 │       - transaction outcome                              │
 │       - domain state transition                           │
 │       - evidence completeness                             │
 └─────────────────────┬───────────────────────────────────┘
                       │ OTLP / local bounded capture
                       ▼
 ┌─────────────────────────────────────────────────────────┐
 │                 DEVScope COLLECTION LAYER               │
 │  Ingestion → Validation → Redaction → Normalization     │
 │                  → Bounded Buffer                        │
 └─────────────────────┬───────────────────────────────────┘
                       ▼
 ┌─────────────────────────────────────────────────────────┐
 │                  DIAGNOSTIC CORE                         │
 │  Evidence Graph / Correlation                             │
 │       → Invariant Evaluator                               │
 │       → Evidence Completeness Gate                        │
 │       → Deterministic Rule Engine                          │
 │       → Hypothesis Ranking / Abstention                   │
 └─────────────────────┬───────────────────────────────────┘
                       ▼
 ┌─────────────────────────────────────────────────────────┐
 │                 LOCAL RESULT INTERFACE                   │
 │  CLI / JSON / Human-readable report                       │
 │  Later: IDE integration                                   │
 └─────────────────────────────────────────────────────────┘
```

This is a logical architecture, not a mandate to deploy every box as a
separate process. The first implementation should minimize process count
and operational complexity.

## 7.3 Recommended module boundaries

Use a multi-module Gradle or Maven build only if it improves independent
testing and dependency boundaries. Avoid creating modules solely for
architectural appearance.

A possible logical structure:

``` text
devscope/
├── docs/
│   ├── product/
│   ├── architecture/
│   ├── decisions/
│   ├── security/
│   ├── benchmarks/
│   └── operations/
├── devscope-core/
│   ├── evidence/
│   ├── correlation/
│   ├── invariant/
│   ├── rules/
│   ├── diagnosis/
│   └── abstention/
├── devscope-otel/
│   ├── ingestion/
│   ├── mapping/
│   ├── redaction/
│   └── compatibility/
├── devscope-java-agent/       # Only if agent-based hooks prove necessary
├── devscope-spring-boot/      # Optional starter/autoconfiguration
├── devscope-cli/
├── devscope-storage/
├── devscope-testkit/
├── devscope-benchmarks/
└── examples/
    └── rideshare/
```

The exact modules should be chosen after the first architecture spike.
Do not implement all modules upfront.

### Module responsibilities

**Core**

-   Framework-independent evidence model.
-   Invariant interfaces and evaluator.
-   Rule engine.
-   Evidence completeness.
-   Diagnosis and abstention.
-   No Spring, Hibernate, Kafka or database vendor dependency.

**OTel adapter**

-   OTLP ingestion or consumption.
-   Mapping of OTel resources, spans and events into the internal model.
-   Semantic-convention compatibility.
-   Attribute allowlisting.
-   Missing/partial telemetry handling.

**Spring integration**

-   Optional Spring Boot autoconfiguration.
-   Transaction lifecycle hooks only where reliable and safe.
-   Explicit invariant registration APIs.
-   No hidden interception that changes business semantics.

**Java agent**

-   Not required by default.
-   Consider only if the needed evidence cannot be obtained through
    OTel, library hooks or explicit APIs.
-   Must have a clear overhead, compatibility and security
    justification.

**CLI**

-   Local inspection.
-   Import or receive a diagnostic evidence bundle.
-   Run deterministic evaluation.
-   Display reports.
-   Export sanitized evidence when explicitly requested.

**Storage**

-   Bounded local persistence.
-   Retention and deletion.
-   Crash-safe writes.
-   No mandatory external database.

**Test kit**

-   Test fixtures.
-   Synthetic event generators.
-   Invariant test helpers.
-   Integration test harness.
-   Reproducible benchmark scenarios.

------------------------------------------------------------------------

# 8. Evidence Model and Data Contracts

This is one of the most important foundations. If evidence identity and
semantics are weak, every downstream diagnosis becomes unreliable.

## 8.1 Required evidence envelope

Each normalized event should carry conceptually:

``` json
{
  "schemaVersion": "1",
  "eventId": "stable-local-event-id",
  "eventType": "DB_OPERATION",
  "observedAt": "2026-12-09T00:00:00Z",
  "monotonicTimeNanos": 0,
  "service": {
    "name": "ride-service",
    "version": "application-build-id",
    "environment": "local"
  },
  "execution": {
    "traceId": "trace-id",
    "spanId": "span-id",
    "parentSpanId": "parent-span-id",
    "transactionId": "optional-safe-id",
    "messageId": "optional-safe-id"
  },
  "operation": {
    "name": "completeRide",
    "kind": "INTERNAL",
    "outcome": "SUCCESS"
  },
  "attributes": {},
  "provenance": {
    "instrumentation": "opentelemetry",
    "instrumentationVersion": "version",
    "completeness": "COMPLETE"
  }
}
```

This is an illustrative contract, not a final schema. Field names,
required/optional semantics, timestamp representation and identifier
constraints must be formally specified.

## 8.2 Identity and causality

-   Use W3C trace context where available.
-   Preserve OTel trace/span IDs unchanged.
-   Keep domain correlation IDs separate from trace IDs.
-   Do not assume a trace ID alone identifies a business transaction.
-   Model asynchronous parentage and links where supported.
-   Preserve message ID, producer/consumer identity and delivery attempt
    when safely available.
-   Represent missing causal links explicitly.

## 8.3 Time

Distributed systems have clock skew. Do not infer strict causality from
wall-clock order alone.

Use:

-   Span parent-child relationships.
-   Message propagation.
-   Transaction boundaries.
-   Monotonic time within a process where available.
-   Explicit uncertainty when only wall-clock timestamps exist.

## 8.4 Evidence provenance

Every piece of evidence must identify how it was obtained:

-   OTel span.
-   OTel event.
-   Explicit DevScope API.
-   Framework integration.
-   Database readback.
-   Test assertion.
-   Imported evidence.
-   Derived value.

Derived evidence must reference the source evidence and transformation
rule.

## 8.5 Completeness

The system must track:

-   Sampling.
-   Dropped spans/events.
-   Buffer overflow.
-   Missing parent spans.
-   Missing transaction outcome.
-   Missing state snapshot.
-   Unsupported instrumentation.
-   Redaction that removed a required field.
-   Clock uncertainty.

A missing event must never be interpreted as proof that an event did not
happen.

------------------------------------------------------------------------

# 9. Invariant System

## 9.1 Do not begin with a large custom DSL

Challenge 08 highlighted a major adoption risk: developers are unlikely
to maintain a second proprietary source of truth for business semantics.

The first release should support the lowest-friction sources available:

1.  Existing reconciliation and audit logic.
2.  Explicit lightweight in-code invariant assertions.
3.  Existing test assertions where the semantics are actually asserted.
4.  Existing state-machine definitions and schemas.
5.  Carefully scoped database constraints for local database invariants.

Test-derived extraction is a later research direction, not a required
MVP feature.

## 9.2 Initial API design direction

An illustrative developer-facing API could look like:

``` java
InvariantDefinition< RideSnapshot > rideLifecycle =
    invariant("ride-lifecycle")
        .description("A completed ride must have started")
        .evaluate(snapshot ->
            snapshot.status() != RideStatus.COMPLETED
                || snapshot.hasReached(RideStatus.RIDE_STARTED)
        );
```

This is only an API sketch. Stage 2 adopts pure Java interfaces,
explicit programmatic registration (no classpath scanning or
reflection), immutable evaluation contexts, and five evaluation statuses
(`SATISFIED`, `VIOLATED`, `INCONCLUSIVE`, `CONTRADICTORY`,
`NOT_EVALUATED`) without coupling `devscope-api` to `devscope-evidence`.

## 9.3 Invariant categories

### State transition

Example:

`REQUESTED → MATCHING → ACCEPTED → DRIVER_ARRIVING → RIDE_STARTED → COMPLETED`

The exact allowed transitions and cancellation exceptions must be
defined by the application.

### Cross-entity aggregate

Example:

`Stock.quantity_allocated == SUM(Allocation.quantity_allocated)`

Requires a defined consistency boundary and a reliable way to observe
both values.

### Uniqueness/exclusivity

Example:

A driver must not have more than one active ride if the domain
explicitly requires exclusivity.

### Event/state consistency

Example:

A `ride.matched` event must correspond to a valid persisted driver
assignment.

### Idempotency

Example:

Repeated delivery of the same event must not create duplicate business
effects.

### Outbox consistency

Example:

A committed business change that requires an event must have a durable
outbox record, subject to the application's outbox design.

## 9.4 Eventual consistency

Every cross-service invariant must define whether it is:

-   Strictly immediate.
-   Transaction-boundary.
-   Eventually consistent with a bounded grace period.
-   Reconciliation-only.
-   Not safely observable by DevScope.

Do not report a violation during an allowed consistency window.

A grace period is not a universal fix. It must be based on the domain's
delivery guarantees and expected behaviour.

## 9.5 Versioning and drift

Invariant definitions must be versioned.

A report must identify the exact invariant version used. Changing an
invariant must not silently reinterpret historical evidence.

If an invariant is extracted from an existing reconciliation task or
test, record the source location and source revision where possible.

------------------------------------------------------------------------

# 10. Diagnostic Reasoning and Abstention

## 10.1 Diagnostic result structure

A diagnostic result should include:

-   Diagnostic ID.
-   Rule/invariant ID and version.
-   Severity.
-   Detection status.
-   Affected service.
-   Trace/request/message/transaction identifiers where available.
-   Violation time or interval.
-   Expected condition.
-   Observed condition.
-   Supporting evidence references.
-   Contradicting evidence references.
-   Evidence gaps.
-   Localization level.
-   Mechanism status.
-   Suggested next inspection step.
-   Reproducibility information.
-   Tool and schema version.

## 10.2 Separate detection from diagnosis

The engine must score and report separately:

1.  Was a violation detected?
2.  Was the responsible request/transaction identified?
3.  Was the introducing operation localized?
4.  Was the underlying technical mechanism identified?
5.  Was the explanation independently verified?

A system may succeed at step 1 and fail at step 4. Do not compress these
into one accuracy number.

## 10.3 Abstention rules

Abstain from a causal claim when:

-   Required evidence is missing.
-   Evidence is sampled or dropped in a relevant interval.
-   Multiple mechanisms explain the same observation.
-   Causal ordering cannot be established.
-   The invariant's consistency boundary is unknown.
-   The operation cannot be uniquely localized.
-   The source mapping is stale or ambiguous.
-   The evidence contradicts the candidate explanation.

The product should still return useful partial information where
possible.

Example:

> Violation detected. The affected ride reached `COMPLETED` without an
> observed `RIDE_STARTED` transition. The trace is incomplete because
> the Kafka consumer span is missing. The invalid state is confirmed
> from the captured state history; the responsible service operation is
> not yet established.

## 10.4 No invented confidence

Start with categorical confidence labels. Numeric scores require
calibration on independent labelled incidents and must be documented.

------------------------------------------------------------------------

# 11. Collection and Performance Design

## 11.1 Lessons from Challenge 05

The synchronous experimental collection approach caused unacceptable
latency increases. The production architecture must not repeat that
design.

In particular, do not:

-   Query the database after every operation.
-   Serialize large event graphs on request threads.
-   Synchronously write every event to disk.
-   Capture arbitrary SQL parameters by default.
-   Perform unbounded stack inspection.
-   Build full execution histories for every request without sampling or
    limits.

## 11.2 Proposed collection strategy

1.  Reuse existing OTel instrumentation where possible.
2.  Add only narrowly scoped hooks for evidence not exposed by OTel.
3.  Use bounded in-memory buffering.
4.  Keep application-thread work minimal.
5.  Perform normalization and evaluation off the critical path where
    correctness permits.
6.  Trigger deeper evidence capture selectively.
7.  Flush evidence when a rule detects a possible violation or when the
    user requests a diagnostic snapshot.
8.  Report dropped events and incomplete evidence.
9.  Apply explicit backpressure policy.

## 11.3 Ring buffer is a hypothesis, not a solution

A ring buffer can retain a recent window of events without unbounded
memory growth. However, it introduces trade-offs:

-   Old events can be overwritten.
-   High event rates can evict relevant context.
-   Flush operations can contend with producers.
-   Event ordering and multi-thread behaviour must be defined.
-   A failure may be detected after relevant evidence has already been
    overwritten.
-   Backpressure can create loss or application overhead.

Benchmark alternatives rather than assuming a lock-free ring buffer is
automatically best.

## 11.4 Performance benchmark protocol

Measure the same application and workload under:

-   Baseline: DevScope absent.
-   OTel only.
-   OTel plus DevScope collection.
-   OTel plus collection and invariant evaluation.
-   OTel plus triggered evidence flush/report.

Measure:

-   Throughput.
-   Average latency.
-   p50, p95 and p99 latency.
-   CPU.
-   Heap and native memory.
-   Allocation rate and GC pauses.
-   Disk writes.
-   Buffer occupancy.
-   Dropped evidence.
-   Application error rate.

Run warm-up and steady-state phases. Repeat trials. Report hardware,
JVM, GC, workload, dataset, concurrency, database configuration and all
instrumentation settings.

Do not compare different workloads or environments and call the
difference DevScope overhead.

------------------------------------------------------------------------

# 12. Security, Privacy and Data Governance

Security and privacy must be part of the first architecture, not a later
feature.

## 12.1 Data minimization

Default deny for sensitive capture.

Do not capture by default:

-   Passwords.
-   Access tokens.
-   Refresh tokens.
-   Authorization headers.
-   Cookies.
-   Full request or response bodies.
-   Payment card data.
-   Personal data not required for a declared diagnostic.
-   Raw SQL bind values.
-   Secrets from environment variables.
-   Full heap dumps.

## 12.2 Allowlist model

Only explicitly approved attributes should enter the diagnostic evidence
store.

Provide:

-   Attribute allowlists.
-   Key-based redaction.
-   Type and length limits.
-   Configurable retention.
-   Safe identifier hashing or tokenization.
-   Sanitized export.
-   Local deletion.
-   Audit records for export actions.

HMAC identifiers can preserve correlation without storing original
identifiers, but key management and linkability risks must be
documented.

## 12.3 SQL capture

Default to statement shape and safe metadata.

Capturing SQL parameters or ORM batch contents may expose personal or
confidential data. Any such capture must be:

-   Disabled by default.
-   Explicitly enabled for a narrow diagnostic scope.
-   Redacted before persistence.
-   Bounded by size.
-   Clearly indicated in the report.
-   Covered by security tests.

## 12.4 Local storage

-   Restrict filesystem permissions.
-   Use a dedicated application data directory.
-   Avoid world-readable temporary files.
-   Define retention and deletion behaviour.
-   Protect exports.
-   Consider encryption at rest if the threat model justifies it.
-   Do not claim encryption makes unsafe collection acceptable.

## 12.5 Threat model

At minimum, assess:

-   Malicious or malformed OTLP input.
-   Oversized attributes and payloads.
-   Denial of service through high event volume.
-   Path traversal in export/import.
-   Local privilege boundaries.
-   Dependency supply-chain compromise.
-   Accidental secret capture.
-   Diagnostic report tampering.
-   Unsafe deserialization.
-   Untrusted project configuration.

------------------------------------------------------------------------

# 13. Reliability and Failure Behaviour

DevScope must fail safely.

If DevScope crashes, becomes unavailable or reaches its resource limit,
the application must continue operating normally.

Required behaviours:

-   No application startup failure solely because optional DevScope
    collection is unavailable, unless the user explicitly configures
    fail-closed behaviour for a specific test environment.
-   No unbounded retry loops.
-   No blocking network calls on application threads.
-   Bounded queues and buffers.
-   Explicit overflow counters.
-   Graceful shutdown and bounded flush time.
-   Corrupt evidence files must not crash the application.
-   Partial evidence must be labelled partial.
-   Duplicate events must be handled idempotently.
-   Out-of-order events must not silently corrupt causal reconstruction.

Define a documented policy for whether each integration is fail-open or
fail-closed. Production monitoring should normally fail open; test
assertions may intentionally fail a test.

------------------------------------------------------------------------

# 14. Developer Experience and Product Form

## 14.1 Avoid a second observability dashboard

The product should complement existing tools.

Initial workflow:

1.  Developer runs or instruments a Java application with OTel.
2.  DevScope consumes local telemetry and selected invariant evidence.
3.  A violation is detected.
4.  DevScope produces a concise, evidence-linked diagnostic.
5.  Developer can open the trace in their existing trace viewer and
    inspect the relevant code.

## 14.2 CLI-first, IDE integration second

Recommended order:

**Stage 1 --- CLI and local report**

-   Validate the engine.
-   Make output reproducible.
-   Keep UI work out of the critical path.
-   Support machine-readable JSON and readable text/Markdown reports.

**Stage 2 --- IntelliJ integration**

-   Open the relevant class/method.
-   Display the invariant and evidence.
-   Link to trace IDs or local trace viewer.
-   Suggest a breakpoint or inspection location.
-   Do not build a full trace viewer.

Do not build a standalone desktop app or separate web dashboard unless
research later shows a real need.

## 14.3 Diagnostic report UX

A report should be concise by default and expandable.

Suggested structure:

``` text
DEVScope DIAGNOSTIC

Status: BUSINESS INVARIANT VIOLATION
Invariant: ride-lifecycle.completed-requires-started
Service: ride-service
Trace: <trace-id>

Observed:
  Ride reached COMPLETED.
  No RIDE_STARTED transition was observed.

Localization:
  Operation: completeRide
  Transaction: <transaction-id>

Evidence:
  - state transition event
  - transaction commit
  - trace/span references

Limitations:
  - Kafka consumer evidence is incomplete.
  - The underlying code-level cause is not confirmed.

Next inspection:
  Inspect the state transition handler and the event consumer.
```

The report must never display a source method as confirmed if source
mapping is inferred or stale.

------------------------------------------------------------------------

# 15. Testing Strategy

Production quality requires more than unit tests.

## 15.1 Core unit tests

Test:

-   Evidence normalization.
-   Identifier preservation.
-   Timestamp handling.
-   Parent-child and message-link reconstruction.
-   Invariant evaluation.
-   Versioned rule behaviour.
-   Abstention.
-   Contradictory evidence.
-   Missing evidence.
-   Duplicate event handling.
-   Out-of-order event handling.
-   Redaction.
-   Retention.
-   Buffer overflow.
-   Serialization compatibility.

## 15.2 Integration tests

Use realistic Java/Spring Boot applications to validate:

-   HTTP request propagation.
-   JDBC spans.
-   Transaction commit/rollback.
-   Hibernate/JPA behaviour where supported.
-   Kafka producer/consumer context propagation.
-   Retry and duplicate delivery.
-   Redis interactions.
-   Outbox patterns.
-   Multiple service boundaries.
-   Application shutdown.
-   Collector unavailability.

## 15.3 Failure-injection scenarios

Create controlled scenarios for:

-   Invalid state transitions.
-   Duplicate event processing.
-   Missing event propagation.
-   Database rollback.
-   Partial transaction failure.
-   Outbox publication delay.
-   Consumer retry and DLT.
-   Redis claim collision.
-   Circuit-breaker open state.
-   Service timeout.
-   Incorrect denormalized state.
-   Incomplete evidence.
-   Healthy exceptional behaviour.

## 15.4 Healthy controls

Every invariant must be tested against legitimate behaviour:

-   Cancellation.
-   Retry.
-   Duplicate delivery that is correctly idempotent.
-   Eventual-consistency delay within the allowed window.
-   Optional business workflows.
-   Partial workflows with valid compensating actions.
-   Multi-warehouse or multi-entity cases.
-   Empty or zero-value cases.

A diagnostic engine that flags every unusual event is not useful.

## 15.5 Independent benchmark corpus

Do not repeat Challenge 03's circularity.

Use incidents that were not used to design the rules being evaluated.
Keep ground truth separate from the evaluator. Use independent reviewers
where possible.

Report:

-   Violation recall.
-   False-positive rate.
-   Localization accuracy.
-   Top-1 and Top-3 localization.
-   Mechanism attribution precision.
-   Appropriate abstention.
-   Misattribution rate.
-   Time to first useful lead.
-   Time to verified root cause.
-   Setup effort.
-   Runtime overhead.

Do not combine these into a single opaque score.

------------------------------------------------------------------------

# 16. Validation Plan and Release Gates

The project should move through explicit gates. A gate is passed only
when evidence is recorded.

## Gate 0 --- Product specification

Exit criteria:

-   Product definition approved.
-   Java/Spring Boot is the only MVP stack.
-   Non-goals documented.
-   Security and privacy requirements documented.
-   Evidence model reviewed.
-   Initial benchmark scenarios selected.
-   Unvalidated assumptions listed.

## Gate 1 --- Incident reproduction

Start with Saleor #19957 as an external reference case and the Cab
Booking project as the primary owned testbed.

Exit criteria:

-   Public incident details independently verified.
-   Reproduction feasibility established.
-   Required state and event evidence identified.
-   Ground truth documented.
-   Healthy controls defined.
-   No unsupported mechanism claims.

If Saleor is impractical to reproduce, retain it as a documented
incident and use a reproducible Java/Spring scenario for the first
executable benchmark.

## Gate 2 --- Evidence-only prototype evaluation

This gate is for a narrowly scoped experimental implementation, not a
user-facing product.

Exit criteria:

-   OTel evidence can be ingested.
-   Evidence identities and ordering are preserved.
-   Missing evidence is represented.
-   Sensitive attributes are redacted.
-   No synchronous database readback is required on the application
    request path.
-   The system can produce a deterministic evidence report.

## Gate 3 --- Invariant evaluation

Exit criteria:

-   At least one real business invariant can be evaluated.
-   Healthy and exceptional controls do not produce unacceptable false
    positives.
-   Invariant versions and provenance are recorded.
-   Eventual-consistency rules are explicit.
-   Abstention works correctly.

## Gate 4 --- Diagnostic value

Exit criteria:

-   Fair comparison against ordinary debugging and OTel/Jaeger/Aspire
    workflow.
-   Same initial problem statement and equivalent evidence access.
-   No hidden answer or fix hints.
-   Investigation time measured with actual participants where feasible.
-   Verified root cause---not merely first guess---is the endpoint.
-   Setup effort included.

## Gate 5 --- Performance and reliability

Exit criteria:

-   Reproducible baseline benchmarks.
-   p95/p99 overhead measured.
-   CPU, memory, allocation, disk and buffer metrics recorded.
-   Backpressure and overload tested.
-   DevScope failure does not break the application.
-   Security and privacy tests pass.

## Gate 6 --- Limited developer preview

Only after earlier gates pass:

-   Publish clear supported-version matrix.
-   Publish known limitations.
-   Provide installation and removal instructions.
-   Provide sample project.
-   Provide sanitized example diagnostics.
-   Document telemetry and privacy behaviour.
-   Collect opt-in feedback without mandatory telemetry.

## Gate 7 --- Production release

Required:

-   Stable configuration and schema compatibility policy.
-   Dependency and license review.
-   SBOM.
-   Security review.
-   Performance regression suite.
-   Upgrade and rollback instructions.
-   Data retention/deletion documentation.
-   Crash and failure behaviour documentation.
-   Release signing and provenance where practical.
-   Support policy and issue templates.

------------------------------------------------------------------------

# 17. Comparison and Differentiation

DevScope should integrate with rather than replace:

-   OpenTelemetry.
-   Jaeger.
-   SigNoz.
-   .NET Aspire Dashboard when useful for OTLP inspection, even though
    DevScope's initial application stack is Java.
-   IntelliJ IDEA debugger.
-   Existing Java test frameworks.
-   Existing application logs and SQL tools.

T2C is an academic reference for test-derived runtime semantic checking.
It should be included in the research baseline where a faithful
comparison is feasible.

## 17.1 The proposed differentiator

The hypothesis is not simply "DevScope detects bugs."

The proposed differentiation is the combination of:

1.  Runtime business-correctness evaluation.
2.  Reuse of existing telemetry and selected application evidence.
3.  Low-friction invariant acquisition.
4.  Operation-level localization.
5.  Evidence-backed diagnostic explanations.
6.  Explicit abstention when causal evidence is insufficient.
7.  Lightweight local execution.
8.  Direct links into the developer's existing IDE and trace workflow.

This combination must be demonstrated, not assumed.

## 17.2 Competitive honesty

Do not claim competitors cannot perform a capability unless their
current documentation, configuration and actual behaviour have been
checked.

Maintain a dated competitor matrix with:

-   Product/version.
-   Feature and limitation.
-   Required configuration.
-   Instrumentation requirements.
-   Local/cloud operation.
-   Infrastructure.
-   License and cost.
-   Evidence source and date.
-   Hands-on validation status.

------------------------------------------------------------------------

# 18. Project Engineering Standards

## 18.1 Language and build

-   Java 21 baseline is the initial preference.
-   Choose a supported build system and pin its wrapper.
-   Use dependency BOMs for Spring and OpenTelemetry alignment.
-   Pin plugin versions.
-   Enable reproducible builds where possible.
-   Avoid unnecessary dependencies.
-   Use static analysis and formatting checks.
-   Keep test and production dependencies separated.

Do not upgrade to the newest framework version simply because it exists.
Choose versions based on support, compatibility and security.

## 18.2 API and schema compatibility

-   Version evidence schemas.
-   Version invariant definitions.
-   Define compatibility rules.
-   Reject unsupported major versions clearly.
-   Support safe migration for local evidence.
-   Never silently reinterpret old evidence under a new schema.

## 18.3 Observability of DevScope itself

DevScope needs internal metrics, but its own telemetry must not create a
recursive collection problem.

Expose local diagnostics such as:

-   Events received.
-   Events dropped.
-   Buffer occupancy.
-   Evaluation duration.
-   Invariant evaluations.
-   Violations detected.
-   Abstentions.
-   Export failures.
-   Storage usage.
-   Collector health.

These metrics must be available locally without requiring an external
monitoring service.

## 18.4 Documentation

Maintain:

-   Product requirements.
-   Architecture overview.
-   Architecture decision records.
-   Threat model.
-   Data-flow and privacy documentation.
-   Supported-version matrix.
-   Installation and removal guide.
-   Configuration reference.
-   Invariant authoring guide.
-   Diagnostic interpretation guide.
-   Benchmark methodology and results.
-   Known limitations.
-   Release notes.
-   Contribution guide.

## 18.5 Repository hygiene

-   Keep a clean main branch.
-   Use small, reviewable changes.
-   Require tests for behaviour changes.
-   Do not commit secrets, local telemetry or raw production evidence.
-   Include sample data that is synthetic or sanitized.
-   Use issue templates for bugs, feature requests and security reports.
-   Keep experimental benchmarks separate from production modules.
-   Track decisions in ADRs rather than relying on chat history.

------------------------------------------------------------------------

# 19. Risks and Mitigations

  ----------------------------------------------------------------------------------
  Risk                    Why it matters          Mitigation
  ----------------------- ----------------------- ----------------------------------
  Missing evidence        Correct diagnosis may   Completeness model and abstention
                          be impossible

  False positives         Developers lose trust   Healthy controls, explicit
                                                  exceptions, independent corpus

  Invariant maintenance   Separate contracts may  Reuse reconciliation logic, tests
                          drift                   and lightweight APIs

  Eventual consistency    Temporary valid states  Explicit boundaries and grace
                          may look broken         windows

  Runtime overhead        Can harm application    Bounded async capture, selective
                          performance             hooks, benchmarks

  Evidence loss under     Race context may        Overflow metrics, retention
  load                    disappear               strategy, triggered snapshots

  Sensitive data capture  Security and privacy    Allowlisting, redaction at
                          exposure                capture, minimal retention

  Framework coupling      Upgrade fragility       Core/adapters separation and
                                                  compatibility matrix

  Overclaiming root cause Misleads developers     Separate
                                                  detection/localization/mechanism
                                                  and abstain

  Tool fatigue            Low adoption            CLI and IDE integration; reuse
                                                  existing trace viewers

  Scope expansion         Delays validation       Java/Spring-only MVP and strict
                                                  non-goals

  Academic benchmark      Misleading product      Independent application-level
  mismatch                claims                  benchmark
  ----------------------------------------------------------------------------------

------------------------------------------------------------------------

# 20. Initial Development Sequence

Do not begin by building a desktop app, dashboard, IDE plugin or
universal Java agent.

Recommended sequence:

### Phase 1 --- Lock requirements and validate the first cases

-   Finalize this specification.
-   Independently verify the Saleor incident.
-   Define Java/Spring Cab Booking scenarios.
-   Define the evidence schema.
-   Define the first invariant API requirements.
-   Define benchmark baselines.
-   Record architecture decisions.

### Phase 2 --- Build the smallest evidence pipeline

Only after Gate 1:

-   Ingest a small, well-defined subset of OTel spans.
-   Normalize evidence.
-   Preserve identifiers and provenance.
-   Redact sensitive attributes.
-   Store a bounded local evidence bundle.
-   Produce a deterministic report.

### Phase 3 --- Add one invariant end to end

-   Implement one explicit invariant.
-   Define its evidence requirements.
-   Evaluate it at a safe boundary.
-   Include healthy and exception controls.
-   Verify abstention.
-   Measure performance.

### Phase 4 --- Prove diagnostic value

-   Compare against ordinary debugging.
-   Compare against OTel plus an existing trace viewer.
-   Measure time to first useful lead and verified root cause.
-   Record false positives and misattribution.
-   Stop or redesign if no meaningful advantage is demonstrated.

### Phase 5 --- Expand carefully

Only after the first invariant has proven value:

-   Add more invariant types.
-   Add Kafka correlation.
-   Add transaction/outbox diagnostics.
-   Add Redis evidence where needed.
-   Add source mapping.
-   Add IntelliJ integration.

Each expansion must be justified by a real diagnostic scenario.

------------------------------------------------------------------------

# 21. First Milestone: What "Working" Actually Means

The first meaningful DevScope milestone is not a polished UI.

It is this:

A Java/Spring Boot application executes a real workflow. The workflow
produces an incorrect business state without an ordinary exception.
DevScope receives the necessary evidence, detects the violated
invariant, identifies the associated request/transaction/operation,
explains what it knows, identifies what it cannot prove, and points the
developer to the smallest useful source area to inspect.

The same system must:

-   Not flag healthy controls.
-   Not invent a technical cause.
-   Not require a paid service.
-   Not require Docker for its basic local workflow.
-   Not break the application if DevScope is unavailable.
-   Stay within measured resource budgets---or clearly report which mode
    exceeds them.

That is the first product proof.

------------------------------------------------------------------------

# 22. Open Decisions That Must Be Resolved Before Implementation

The following are deliberately not presented as solved:

1.  Should the first collector run in-process, as a local sidecar, or
    support both?
2.  Should DevScope consume OTLP directly, use an embedded OTel
    Collector, or integrate with an existing local Collector?
3.  Which exact Java, Spring Boot, OpenTelemetry, JDBC, Hibernate and
    Kafka versions form the first compatibility matrix?
4.  What is the safest transaction boundary for invariant evaluation
    without synchronous database readbacks?
5.  How can before/after state be captured without changing application
    behaviour?
6.  Which invariants can be evaluated from spans and events alone?
7.  Which require explicit application hooks?
8.  What evidence must be retained before a violation is known?
9.  How should the bounded buffer handle high event rates and concurrent
    producers?
10. Which local storage format offers the best balance of simplicity,
    crash safety and footprint?
11. How should source mapping work across compiled classes, build
    artifacts and changing source revisions?
12. How should DevScope distinguish a missing event from an event that
    never occurred?
13. What is the minimum invariant authoring API that developers will
    actually maintain?
14. How should invariant exceptions and eventual-consistency windows be
    reviewed and versioned?
15. What is the smallest useful IntelliJ integration?
16. Which exact performance benchmark and hardware profile will define
    the 3% target?
17. What minimum independent incident corpus is available and
    reproducible?
18. What is the policy for production use versus local development and
    test environments?

Each decision should have an Architecture Decision Record (ADR)
containing context, alternatives, decision, consequences, evidence and
revisit conditions.

------------------------------------------------------------------------

# 23. Final Product Decision

## Approved as the working direction

-   Product: DevScope.
-   Initial ecosystem: Java / Spring Boot only.
-   Core: deterministic runtime correctness and diagnostic engine.
-   Evidence foundation: OpenTelemetry plus selective explicit
    application evidence.
-   Initial product form: local-first CLI/report workflow.
-   Later user experience: IntelliJ integration and links to existing
    trace viewers.
-   Primary testbed: existing Cab Booking microservices project.
-   Initial correctness focus: explicit business invariants and selected
    technical failure patterns.
-   Operating model: free, open-source, local-first, no mandatory paid
    services.
-   Behaviour: detect, correlate, localize, explain evidence and
    abstain.
-   Non-goal: automatic bug fixing.

## Not yet approved

-   A broad production release.
-   A universal Java agent.
-   A separate observability backend.
-   A custom invariant DSL.
-   AI-based diagnosis.
-   Cross-language support.
-   Claims of sub-3% overhead.
-   Claims of superior developer investigation time.
-   Claims of universal root-cause identification.

## Final principle

**Build evidence-backed diagnostic value before building product surface
area.**

DevScope should earn every layer of complexity through a demonstrated
developer benefit. The first implementation should be the smallest
system capable of proving that benefit---not a miniature version of an
imagined finished platform.
