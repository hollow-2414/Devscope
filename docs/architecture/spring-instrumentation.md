# Stage 4 Architecture: Java / Spring Boot Runtime Instrumentation

> Current implementation reference for the Spring integration. The current overall topology is the in-process constrained hybrid in [ADR-002](../adr/ADR-002-constrained-hybrid-runtime-architecture.md). OpenTelemetry/OTLP remains optional interoperability work and is not required by this integration.

**Status:** Implemented & Verified reference for the optional Spring instrumentation adapters
**Target Baseline:** Java 21 + Spring Boot `3.4.1` (`spring-tx:6.2.1`, `spring-webmvc:6.2.1`)
**Modules:** `devscope-api` (capture contracts), `devscope-spring-boot-autoconfigure`, `devscope-spring-boot-starter`

---

## 1. Approved Scope & Decisions

- **Trace context:** Validated W3C `traceparent` extraction only in Stage 4; OpenTelemetry API/SDK compile dependency is deferred.
- **Transaction identity:** Generated per physical Spring transaction (`REQUIRED` participants share identity; `REQUIRES_NEW` receives a distinct identity).
- **Operation interception:** Explicit `DevScopeClient` calls and opt-in `@DevScopeObserved` only; no broad `@Service` interception or classpath scanning.
- **Adapter role:** Spring, JDBC and Spring Kafka integrations are optional evidence sources. They
  emit through the existing `DevScopeClient` / `DefaultDevScopeClient` path; they do not define the
  canonical evidence model or correctness semantics.

---

## 2. Transaction Lifecycle Design (`TransactionExecutionListener` + `TransactionSynchronization`)

- **`TransactionExecutionListener` (Spring 6.1+ / 6.2.1):** Fires at the `ConfigurableTransactionManager` boundary (`afterBegin`, `afterCommit`, `afterRollback`), receives `Throwable` on begin/commit/rollback failures, exposes `TransactionExecution.isNewTransaction()`, `isNested()`, `isReadOnly()`, `isRollbackOnly()`, and fires even when synchronization is inactive.
- **`TransactionSynchronization.afterCompletion(int status)`:** Distinguishes `STATUS_COMMITTED`, `STATUS_ROLLED_BACK`, and `STATUS_UNKNOWN` (heuristic/indeterminate completion).
- **Single-record guarantee per physical transaction:**
  1. `afterBegin(tx, beginFailure)` with `tx.hasTransaction() && tx.isNewTransaction()` pushes a new `TxScope(transactionId, AtomicBoolean terminalEmitted)` onto `ExecutionScopeHolder`'s thread-local stack and emits one `TRANSACTION_BEGIN` event (or `Outcome.FAILURE` if `beginFailure != null`).
  2. Inner `REQUIRED` participants (`!tx.isNewTransaction()`) inherit the active `transactionId` without emitting duplicate `TRANSACTION_BEGIN` or terminal events.
  3. `REQUIRES_NEW` has `isNewTransaction() == true` while the outer transaction is suspended, so it pushes a distinct `transactionId` onto the stack and pops on completion.
  4. When `tx.isNewTransaction()` completes via `TransactionSynchronization.afterCompletion(STATUS_UNKNOWN)` or `TransactionExecutionListener.afterCommit`/`afterRollback`, `terminalEmitted.compareAndSet(false, true)` guarantees **at most one** terminal event (`TRANSACTION_COMMIT`, `TRANSACTION_ROLLBACK`, or `Outcome.UNKNOWN`) per physical transaction, and pops `TxScope` in `finally`/completion.

---

## 3. Event Ordering & Causality Semantics

- A process-global `AtomicLong` `sequenceNumber` (paired with startup `serviceInstanceId`) represents **local observation order** across events emitted in that process—**not** causal ordering across concurrent threads.
- Causal relationships are represented **only** by explicit `EvidenceRelationship` links (`CAUSED_BY`, `ASYNC_FOLLOWS_FROM`) or explicit thread handoff snapshots (`ExecutionScopeHolder.wrap(...)` / `TaskDecorator`), never inferred from cross-thread `sequenceNumber` or wall-clock timestamps.

---

## 4. Queue & Loss-Accounting Guarantees

- **Bounded non-capacity-waiting admission:** `ArrayBlockingQueue.offer(...)` is non-blocking on capacity (never waits for space or disk I/O), though under high concurrency its single internal lock has measurable contention (to be benchmarked; never claimed as "zero blocking").
- **Loss accounting across collector & storage:**
  - `AsyncBatchingEvidenceCollector` tracks `collectorAttempted`, `collectorAccepted`, `collectorDroppedQueueFull`.
  - `LocalEvidenceStore` tracks `StorageHealthMetrics` (`attemptedWrites`, `acceptedToQueue`, `persistedRecords`, `rejectedWrites`).
  - Both collector-dropped counts and storage-rejected counts are surfaced in `EvidenceCompleteness` (`droppedEventCount`, `queueOverflowCount`) and health snapshots. **A loss event is never claimed to be persisted to disk if `LocalEvidenceStore` rejected or failed to write it.**

### Admission receipts and lifecycle notifications

`recordWithReceipt()` returns a `CompletionStage<BundleAdmissionReceipt>`. `ACCEPTED` means the
containing bundle was accepted by the bounded storage queue and includes its bundle ID. It does
not mean that the bundle is persisted or durable. `PERSISTED` is emitted only after the storage
writer completes the configured write and sync boundary. `FAILED` and `DROPPED` represent failed
or abandoned work and must not be investigated as persisted evidence.

Lifecycle notifications are delivered asynchronously by the bounded lifecycle dispatcher and are
best effort. Listener callbacks are isolated from capture and persistence, but applications must
retain the admission receipt and use bounded waits. A callback should signal persistence and run
investigation on an application-owned executor.

The current completeness counters are bundle-wide. Collector queue drops, storage queue
rejections, storage failures and shutdown losses are attached to subsequent bundle completeness
metadata where the collector can account for them. Source names may appear in `missingSources`,
but there is no general per-source or per-trace loss counter.

---

## 5. Privacy When Tokenization Is Unavailable

- Default-deny privacy applies before enqueueing (`EvidenceAttributeSanitizer` + `DefaultRedactionPolicy`).
- If an attribute or `entityId` is configured for HMAC tokenization (`tokenizedKeys`) but no valid `IdentifierTokenizer` / HMAC key (`>= 16` bytes, 32 random bytes recommended) is available:
  - The raw identifier is **never** stored as a fallback.
  - The field is omitted/redacted (`RedactionAction.REDACTED_SENSITIVE_KEY` or omitted `entityId`) and recorded in `missingFields` (`attribute:<key>` or `execution.entityId`), or rejected if strict validation is enabled.

---

## 6. `@DevScopeObserved` Proxy Limitations

- Spring AOP proxies do **not** intercept self-invocation (`this.observedMethod()` inside the same bean), `private`/`final`/`static` methods, or classes marked `final`.
- Non-Spring-managed instances (`new MyService()`) are not intercepted.
- Methods returning reactive/async wrappers (`CompletableFuture`, `Mono`, `Flux`) only observe synchronous invocation/return unless explicit async completion hooks are used; Stage 4 treats `@DevScopeObserved` as synchronous method-boundary observation.
- `TaskDecorator` provides the supported bounded async handoff capture for decorated Spring task
  execution. It does not propagate transaction resources or prove downstream completion outside
  the captured task boundary.
- JDBC and Spring Kafka adapters are opt-in and version-bounded. JDBC statement success does not
  prove commit, Kafka listener success does not prove offset commit, and producer/consumer
  identifiers provide association only unless an explicit causal relationship is recorded.
- Reactive execution, arbitrary executor handoffs, non-Spring threads and cross-process
  producer-to-consumer workflows can remain incomplete or outside the single-bundle investigation
  scope. Missing evidence must remain visible and can reduce an invariant result to
  `INCONCLUSIVE`.
