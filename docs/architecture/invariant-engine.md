# Stage 2 Architecture: Invariant Evaluation Engine

> Historical Stage 2 baseline. The invariant engine is implemented and participates in the current constrained-hybrid runtime described in [ADR-002](../adr/ADR-002-constrained-hybrid-runtime-architecture.md). The deferred items below describe the state of this document when it was written.

**Status:** Implemented & Verified (`devscope-api` + `devscope-invariants`)
**Target Modules:** `devscope-api` (public contracts), `devscope-invariants` (new module)
**Current boundary:** The engine owns invariant semantics and deterministic evaluation. Storage/replay and Spring capture are integrated by later modules; optional OTLP, CLI and IDE work remain separate or deferred.

---

## 1. Module Dependency Graph (Acyclic)

```mermaid
flowchart BT
    api["devscope-api (zero runtime dependencies)"]
    core["devscope-core"]
    evidence["devscope-evidence"]
    invariants["devscope-invariants (Stage 2)"]

    core --> api
    evidence --> api
    evidence --> core
    invariants --> api
    invariants --> core
    invariants --> evidence
```

- `devscope-api` exposes pure invariant contracts (`io.devscope.api.invariant.*`) using only `devscope-api` and JDK types (`Instant`, `Duration`, `Optional`, `List`, `Set`, `Map`).
- `devscope-api` never depends on `devscope-evidence` or `devscope-invariants`.
- `devscope-invariants` implements `InvariantEvaluationContext`, normalized state-history views, scope-aware completeness, partial-order analysis, registry, runner, and the five generic invariant families.
- `DiagnosticProjector` and `DiagnosticReportRenderer` consume evaluation results and replayed evidence deterministically. They do not infer unsupported root causes.

---

## 2. Stage 1 Schema Baseline (Verified Against Implementation)

Verified directly in `devscope-api` and `devscope-evidence`:
- `EventType` includes `DOMAIN_STATE_CHANGE`, `COLLECTION_GAP`, `EVIDENCE_DROPPED`, `TRANSACTION_BEGIN`, `TRANSACTION_COMMIT`, `TRANSACTION_ROLLBACK`, `MESSAGE_PUBLISH`, `MESSAGE_CONSUME`, `SERVICE_OPERATION`, `HTTP_SERVER`, `HTTP_CLIENT`, `DB_CLIENT`, `CACHE_OPERATION`, `INVARIANT_BOUNDARY`, `INVARIANT_RESULT`, `EXPORT_FAILURE`.
- `RelationshipType` includes `PARENT_CHILD`, `CAUSED_BY`, `ASYNC_FOLLOWS_FROM`, `CORRELATED_WITH`, `DERIVED_FROM`.
- `EvidenceCompleteness` is **bundle-level** (`expectedSources`, `observedSources`, `missingSources`, `droppedEventCount`, `queueOverflowCount`, `samplingApplied`, `truncatedAttributeCount`, `redactedAttributeCount`, `unsupportedEventCount`, `clockUncertainty`, `transactionBoundaryKnown`, `correlationKnown`, `stateSnapshotComplete`).
- **Stage 1 limitations impacting Stage 2:**
  - `EvidenceCompleteness` does not natively track per-trace/per-transaction loss counts.
  - `COLLECTION_GAP` and `EVIDENCE_DROPPED` exist in `EventType`, but Stage 1 does not yet enforce a standardized scope-attribute contract on them.
  - `EvidenceCompleteness.stateSnapshotComplete` and `samplingApplied` are bundle-wide booleans without per-scope population descriptors.

These limits remain current. Source-specific loss may be named through `missingSources`, but the
canonical counters are bundle-wide unless an explicit scoped evidence contract is present.

---

## 3. Scope-Aware Completeness & Loss Semantics

`TargetScope` controls which observed records an invariant evaluates; it does not turn the
bundle-level loss counters into source-scoped or transaction-scoped counters. A source or
transaction label is useful for scope reasoning only when an explicit contract identifies the
lost population and its relationship to that target. `missingSources` alone is not such a
contract.

```mermaid
flowchart TD
    A["Inputs: InvariantRequirements, TargetScope, EvidenceBundle"] --> B{"Environment allowed?"}
    B -- No --> NE1["NOT_EVALUATED (ENVIRONMENT_RESTRICTED)"]
    B -- Yes --> C{"Grace window active?"}
    C -- Yes --> NE2["NOT_EVALUATED (WITHIN_GRACE_WINDOW)"]
    C -- No --> D{"Contradictory tx/state in scope?"}
    D -- Yes --> CON["CONTRADICTORY"]
    D -- No --> E{"Required events, attrs, tx outcome present?"}
    E -- No --> INC1["INCONCLUSIVE (MISSING_REQUIRED_EVIDENCE / UNKNOWN_TRANSACTION_OUTCOME)"]
    E -- Yes --> F{"Any unknown-scope loss, relevant loss, or unverified sampling?"}
    F -- Yes --> INC2["INCONCLUSIVE (EVIDENCE_LOSS / SAMPLING_AFFECTS_REQUIREMENTS)"]
    F -- No --> G{"Order-dependent and order ambiguous?"}
    G -- Yes --> INC3["INCONCLUSIVE (CAUSAL_ORDER_AMBIGUOUS)"]
    G -- No --> H["Run pure Invariant.evaluate(context)"]
```

- **Unknown loss scope is potentially relevant:** When `droppedEventCount > 0` or `queueOverflowCount > 0` at bundle level without explicit scoped accounting proving the current scope is unaffected, the engine **must not** assume the loss is harmless and **must** return `INCONCLUSIVE` (`EVIDENCE_LOSS`).
- **Explicit, reliable scope relation required:** Loss may be treated as non-blocking only when every unit of loss has an explicit, reliable scope relationship to the invariant target and that relationship proves the lost population is disjoint. A `missingSources` label by itself does not establish disjointness, and the current bundle-level counters do not provide that proof. Without such a relationship, potentially relevant or unknown loss remains `INCONCLUSIVE` (`EVIDENCE_LOSS`).
- **Sampling:** Because `EvidenceCompleteness.samplingApplied` is a bundle-level boolean, `samplingApplied == true` conservatively yields `INCONCLUSIVE` (`SAMPLING_AFFECTS_REQUIREMENTS`) for any invariant whose predicate depends on absent events or complete populations.

---

## 4. Causal Ordering & Relationship Semantics

| Relationship / Signal | Ordering Meaning |
|---|---|
| `PARENT_CHILD` (child $\rightarrow$ parent, or `parentSpanId`) | Structural containment/invocation only. Does **not** prove execution order between sibling operations and does **not** alone prove whether a parent's state mutation preceded or followed a child's state mutation. |
| `CAUSED_BY` (effect $\rightarrow$ cause) | Establishes causal precedence (`cause` happened-before `effect`). |
| `ASYNC_FOLLOWS_FROM` (consumer $\rightarrow$ producer) | Establishes asynchronous causal precedence (`producer` happened-before `consumer`). |
| `CORRELATED_WITH` | Non-directional association only; **never** causal ordering. |
| `DERIVED_FROM` / `provenance.derivedFromEventIds` | Provenance/derivation only; **never** execution ordering between underlying events. |
| `sequenceNumber` / `monotonicTimeNanos` | Local ordering **only** when both events share the same `service.name` and non-empty `service.instanceId`. |

- Cross-service wall-clock timestamps (`observedAt`, `sourceTimestamp`) never prove causal order (`AMBIGUOUS` $\rightarrow$ `INCONCLUSIVE`).
- Causal cycles or same-instance sequence inversions relative to causal edges yield `CONTRADICTORY`.

---

## 5. Evaluation Granularity, Exceptions, and Aggregation

- **Granularity:**
  - *Per-occurrence invariants* (`StateTransitionInvariant`, `RequiredPredecessorInvariant`, `EventStateConsistencyInvariant`) emit one `InvariantEvaluationResult` per target occurrence.
  - *Per-scope invariants* (`CounterReconciliationInvariant`, `UniquenessInvariant`) emit one `InvariantEvaluationResult` per evaluated population/key scope.
- **Exceptions:** An explicit exception (`EXPLICIT_EXCEPTION`) applies only to the specific occurrence carrying that flag (`NOT_EVALUATED` / `EXPLICIT_EXCEPTION`) and **never** hides `VIOLATED`, `CONTRADICTORY`, or `INCONCLUSIVE` results on other occurrences.
- **Deterministic aggregation:** Batch/bundle summaries use the same five `EvaluationStatus` values with strict precedence:
  `CONTRADICTORY` > `VIOLATED` > `INCONCLUSIVE` > `SATISFIED` > `NOT_EVALUATED`, while preserving all individual results.

---

## 6. Invariant Family Semantics (Summary)

1. **`StateTransitionInvariant`:** Evaluates each `DOMAIN_STATE_CHANGE` transition independently; empty `previousState` yields `INCONCLUSIVE` unless explicitly permitted.
2. **`RequiredPredecessorInvariant`:** Evaluates each target state occurrence independently. A predecessor occurring *after* a target occurrence never satisfies it. Missing predecessor + complete history $\rightarrow$ `VIOLATED`; missing predecessor + incomplete history $\rightarrow$ `INCONCLUSIVE`; ambiguous ordering $\rightarrow$ `INCONCLUSIVE`; contradictory ordering $\rightarrow$ `CONTRADICTORY`; multiple predecessors before the target satisfy it unless forbidden.
3. **`CounterReconciliationInvariant`:** Bundle-level `stateSnapshotComplete` alone is insufficient without explicit population scope/membership completeness (`POPULATION_INCOMPLETE` $\rightarrow$ `INCONCLUSIVE`). Preserves duplicate child records (no silent deduplication).
4. **`UniquenessInvariant`:** Keys active ownership by distinct active owner IDs within a complete population scope (`POPULATION_INCOMPLETE` $\rightarrow$ `INCONCLUSIVE` on partial data; `> 1` distinct active owners $\rightarrow$ `VIOLATED`).
5. **`EventStateConsistencyInvariant` & Correlation Contract:**
   Association, business-operation identity, and causal ordering are strictly separated in `InvariantEvaluationContext` (exposed via distinct `CorrelationView`, `StateHistoryView`, and `OrderingView` interfaces in `devscope-api`):

   | Identifier | What It Establishes | What It Cannot Establish |
   |---|---|---|
   | `transactionId` | Shared local ACID transaction unit of work. | Causal order within the transaction; same business entity without matching `(entityType, entityId)`; cross-service identity. |
   | `correlationId` | Logical workflow/business correlation across operations or services (association). | Same ACID transaction; causal order; same individual business operation or entity (one `correlationId` may span retries or multiple entities). |
   | `messageId` | Shared message identity linking publish and delivery/consume records (association). | Causal order on its own (without `ASYNC_FOLLOWS_FROM` / `CAUSED_BY` or local sequence); consumer success; that a downstream state change came from a specific delivery rather than a retry/concurrent operation. |
   | `EvidenceRelationship.correlationKey` | Explicit key explaining how a relationship edge (`CORRELATED_WITH`, `ASYNC_FOLLOWS_FROM`, etc.) was matched. | Causal order (when on `CORRELATED_WITH`); same business operation or transaction. |
   | `traceId` | Distributed request/trace grouping. | Same business operation, same entity, or causal order. Never used alone for event-state matching. |

   - **Matching & Identity Rules:**
     - Correlation candidates are surfaced by `CorrelationView` with their explicit `CorrelationMatchBasis` (`EXPLICIT_CAUSAL_LINK`, `CORRELATED_RELATIONSHIP`, `TRANSACTION_AND_ENTITY`, `CORRELATION_AND_ENTITY`, `MESSAGE_ID`), preserving `correlationKey`, `matchedEventIds`, and `OrderingView` relation separately.
     - **Same business operation identity** is never inferred from a correlation match alone; invariants requiring operation-level identity must explicitly verify `(entityType, entityId)` (and `operation.name` / `transactionId` where applicable).
     - **Shared identifier $\neq$ causal order:** Causal ordering is evaluated independently via `OrderingView` (`CAUSED_BY`, `ASYNC_FOLLOWS_FROM`, or same-instance `sequenceNumber` / `monotonicTimeNanos`).
   - **Multiple, Conflicting, and Ambiguous Matches:**
     - *Multiple matches with incompatible states/outcomes* for the same entity/operation scope $\rightarrow$ `CONTRADICTORY` (`CONTRADICTORY_STATE_HISTORY`).
     - *Conflicting identifiers* (e.g., linked records disagree on non-empty `(entityType, entityId)` or `correlationId` for a single-entity scope) $\rightarrow$ `CONTRADICTORY` (`CONTRADICTORY_CORRELATION`).
     - *Multiple ambiguous matches* (e.g., multiple distinct entities/operations match a `correlationId` or `messageId` without a unique selector) or *missing identity* (`correlationKnown == false`, or only `traceId` shared) $\rightarrow$ conservatively `INCONCLUSIVE` (`AMBIGUOUS_CORRELATION` or `MISSING_REQUIRED_EVIDENCE`).

---

## 7. Result Statuses, Reason Codes, and Failure Isolation

Exact primary statuses (`EvaluationStatus`): `SATISFIED`, `VIOLATED`, `INCONCLUSIVE`, `CONTRADICTORY`, `NOT_EVALUATED`.

`EvaluationReasonCode`: `PREDICATE_SATISFIED`, `PREDICATE_VIOLATED`, `SCOPE_NOT_APPLICABLE`, `EXPLICIT_EXCEPTION`, `WITHIN_GRACE_WINDOW`, `ENVIRONMENT_RESTRICTED`, `MISSING_REQUIRED_EVIDENCE`, `EVIDENCE_LOSS`, `SAMPLING_AFFECTS_REQUIREMENTS`, `UNKNOWN_TRANSACTION_OUTCOME`, `CAUSAL_ORDER_AMBIGUOUS`, `AMBIGUOUS_CORRELATION`, `POPULATION_INCOMPLETE`, `CONTRADICTORY_TRANSACTION_OUTCOME`, `CONTRADICTORY_STATE_HISTORY`, `CONTRADICTORY_CORRELATION`, `EVALUATOR_ERROR`.

**Failure isolation:** `EvaluatorRunner` catches `RuntimeException` from custom `Invariant` implementations, records `NOT_EVALUATED` (`EVALUATOR_ERROR`) with sanitized details (never exposing secrets/raw attributes), and continues evaluating other invariants unless `failOnEvaluatorError == true` (strict test mode). **Fatal JVM `Error`s (e.g., `OutOfMemoryError`) are never caught or recovered from.**
