# Unresolved Engineering Decisions (For Review)

## Current architecture decision

The accepted constrained-hybrid direction is recorded in [ADR-002](adr/ADR-002-constrained-hybrid-runtime-architecture.md). The supported path is an in-process Spring Boot starter with bounded asynchronous capture and a technology-independent canonical admission boundary. This resolves the immediate topology question without resolving optional future OTLP transport or daemon/agent work.

Per `DevScope_Production_Engineering_Coding_Manual.md` (Section 25) and Stage 0/Stage 1 constraints, the following decisions are **deliberately left unresolved** and have not been guessed or hardcoded:

## Build & Tooling Items (Stage 0 Review)

1. **Maven Wrapper (`mvnw` / `mvnw.cmd`)**: `maven-wrapper-plugin` is not cached in the local `.m2` repository, and builds are verified offline with system Maven `3.9.16`. Confirm whether to generate the wrapper using `mvn wrapper:wrapper -Dmaven=3.9.16` (requires network fetch of the wrapper plugin).
2. **Code Formatting & Static Analysis Maven Plugins**: `.editorconfig` is configured for IDE/editor consistency. `spotless-maven-plugin`, `checkstyle`, and `maven-enforcer-plugin` are not cached in the local `.m2` repository. Confirm which formatting/linting plugin(s) should be pinned once online plugin resolution is desired.
3. **JDK Matrix Testing**: The project is compiled and tested with Microsoft OpenJDK `21.0.12`. Broader vendor/JDK matrix testing remains pending.

## Stage 1 Review Closure (Resolved & Remaining)

1. **Schema Version `"1"` (Resolved)**: `"1"` is confirmed as the initial canonical evidence schema version; the conflicting `"Evidence schema v0"` reference in `DevScope_Production_Engineering_Coding_Manual.md` has been aligned to `"1"`.
2. **Deterministic JSON Test Fixture Codec (Resolved for Stage 1)**: `CanonicalJsonEvidenceCodec` is retained for deterministic test fixtures and canonical round-trip verification. Final production storage-segment encoding (Protobuf vs length-prefixed JSON/CBOR) and OTLP encoding remain **unresolved** and deferred to their respective phases.
3. **HMAC Key Policy (Partially Resolved / Lifecycle Unresolved)**: Caller-provided HMAC keys are retained, with a 16-byte minimum floor (`MIN_KEY_BYTES = 16`) and a recommended 32-byte cryptographically random key (`RECOMMENDED_KEY_BYTES = 32`) for HMAC-SHA256. Key persistence, rotation, and lifecycle remain **unresolved** and deferred to the local storage/CLI phase. Secret keys must never be hardcoded, logged, or exposed.

## Stage 2 Architecture Review Items (Proposed — Pending Implementation Approval)

1. **Module Dependency & API Contract Placement (Resolved in Proposal)**: `devscope-api` owns `Invariant`, `InvariantRegistry`, `InvariantEvaluationContext` (interface), and `InvariantEvaluationResult` using only `devscope-api` and JDK types; `devscope-invariants` depends on `devscope-api`, `devscope-core`, and `devscope-evidence` (acyclic).
2. **Evaluation Statuses (Resolved in Proposal)**: Five statuses (`SATISFIED`, `VIOLATED`, `INCONCLUSIVE`, `CONTRADICTORY`, `NOT_EVALUATED`) paired with `EvaluationReasonCode`.
3. **Stage 2 Scope (Historical proposal)**: The original Stage 2 scope was `devscope-api` + `devscope-invariants`; the invariant engine and deterministic diagnostic projection are now implemented and verified. There is no separate `devscope-diagnostics` module.
4. **Remaining Open Questions for Stage 2 & Later**:
   - **Scoped loss & sampling metadata**: Stage 1 `EvidenceCompleteness` tracks `droppedEventCount`, `queueOverflowCount`, and `samplingApplied` at bundle level only, and `COLLECTION_GAP`/`EVIDENCE_DROPPED` do not yet enforce standardized scope attributes. Until scoped loss/sampling contracts are introduced, bundle-level loss/sampling conservatively yields `INCONCLUSIVE` when it could affect the evaluated scope or population.
   - **Population completeness contract**: Bundle-level `stateSnapshotComplete` alone does not define population membership for `CounterReconciliationInvariant` or `UniquenessInvariant`; explicit population-boundary attributes or `INVARIANT_BOUNDARY` conventions remain to be standardized.
   - **Cross-service causal ordering beyond Stage 1 `RelationshipType`s**: Current Stage 1 relationships (`PARENT_CHILD`, `CAUSED_BY`, `ASYNC_FOLLOWS_FROM`, `CORRELATED_WITH`, `DERIVED_FROM`) do not define a sibling-to-sibling execution-order edge (`PRECEDED_BY`). `PARENT_CHILD` does not imply sibling or event-level mutation order; sibling ordering remains `AMBIGUOUS` (`INCONCLUSIVE`) unless explicit causal links or same-instance `sequenceNumber`/`monotonicTimeNanos` exist.
   - **Process-instance scoping for local sequence numbers**: `TimestampInfo.sequenceNumber` / `monotonicTimeNanos` require `service.name` + non-empty `service.instanceId`; when `instanceId` is absent, ordering remains `AMBIGUOUS`.
   - **Strict-test mode exception policy**: Confirm whether `failOnEvaluatorError` belongs solely on `EvaluationEngineConfig` in `devscope-invariants` (default `false`, i.e., `NOT_EVALUATED` with `EVALUATOR_ERROR`; fatal JVM `Error`s are never caught).
   - **Correlation & entity-identity limitations in Stage 1**: Stage 1 `ExecutionContext` makes `entityType`, `entityId`, `transactionId`, `correlationId`, and `messageId` optional, and `EvidenceRelationship.correlationKey` is optional. When emitters omit `(entityType, entityId)` or causal links (`CAUSED_BY`/`ASYNC_FOLLOWS_FROM`), `EventStateConsistencyInvariant` must conservatively return `INCONCLUSIVE` rather than inferring same-operation identity or causal order from `correlationId`/`messageId`/`traceId`.

## Implemented decisions with bounded limitations

1. **Invariant boundary API**: Explicit registration through the existing `Invariant` / `InvariantRegistry` contracts is implemented. No automatic discovery is provided.
2. **Transaction integration**: Spring transaction begin, commit, rollback and unknown outcomes are implemented with physical-transaction identity and `REQUIRES_NEW` separation. Nested/savepoint semantics and cross-process transactions remain limited.
3. **SQL fingerprinting**: Opt-in JDBC fingerprint capture is implemented and validated with H2. Raw SQL, literals, bind values and credentials are not persisted. Universal driver, ORM and reactive-driver compatibility is not claimed.
4. **Kafka correlation**: Opt-in Spring Kafka producer/consumer lifecycle evidence and explicit message-ID association are implemented and validated with an embedded broker. Listener success is not offset-commit proof, and cross-process/multi-bundle investigation remains unsupported.

## Deferred Architecture Decisions (Manual Section 25)

1. **OTLP Transport**: `otlp-grpc` vs `otlp-http` remains unresolved for optional interoperability work. It is not a required runtime path.
2. **Optional transport delivery**: Standard OTel batch exporter versus another bounded optional transport remains unresolved. The supported in-process path uses the existing bounded collector queue.
3. **Queue Implementation**: The current implementation uses its existing bounded collector queue. Alternatives remain unresolved for any optional future transport path.
4. **Alternative evidence segment encoding**: The current `.dse` default is deterministic JSON through `JsonRecordPayloadCodec`; replacing it with Protobuf or CBOR is deferred and would require explicit approval.
5. **Alternative local index**: The current compact `LocalMetadataIndex` is the supported implementation; SQLite or another replacement is deferred and would require explicit approval.
6. **Source Mapping**: Build SHA / debug symbol linkage (Phase 6+).
7. **Production Capture Mode**: Overhead and threat review prior to enabling `production-safe` mode (Phase 9).
8. **Retention Defaults**: Exact disk/age defaults based on measured trace sizes (Phase 3/9).
9. **Report Confidence Calibration**: Categorical labels only until calibrated against a blind incident corpus (Phase 8/9).
