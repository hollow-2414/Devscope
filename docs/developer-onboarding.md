# DevScope Developer Onboarding

## Current validation status

The reusable Spring integration and programmatic investigation pipeline are validated by the
repository's Spring tests, including `EndToEndPipelineAndIsolationTest`,
`InvestigationAutoConfigurationTest`, and the isolated standalone application validation:

```text
Spring capture → local segment storage → replay → invariant evaluation
  → diagnostic projection → deterministic plain-text report
```

`StandaloneSpringApplicationValidationTest` starts an ordinary non-web Spring Boot context,
registers an explicit invariant, records valid and invalid transitions through the public APIs,
waits for `PERSISTED`, investigates by the receipt-provided bundle ID, and reopens the same local
store to verify replay after restart. This is an isolated integration-test application rather
than a separately packaged sample distribution.

## What DevScope does

DevScope captures privacy-bounded runtime evidence, persists it locally, evaluates explicitly
registered invariants, and produces deterministic evidence-backed diagnostic reports. It does not
repair business data, infer unsupported root causes, or treat shared trace/correlation/entity IDs as
causal proof.

## Developer Preview quickstart

This is the shortest supported single-bundle journey. It uses the public Spring Boot starter and
APIs only. The complete runnable reference is [samples/standalone-orders](../samples/standalone-orders/README.md).
For a fresh consumer with a complete copyable counter-reconciliation example, see the
[executable stranger quickstart](stranger-quickstart.md).

### Prerequisites and installation

Use Java 21 and Spring Boot 3.4.x. The repository currently builds the starter as the local
snapshot `io.devscope:devscope-spring-boot-starter:0.1.0-SNAPSHOT`:

```xml
<dependency>
  <groupId>io.devscope</groupId>
  <artifactId>devscope-spring-boot-starter</artifactId>
  <version>0.1.0-SNAPSHOT</version>
</dependency>
```

For a checkout-based first run, install the snapshot modules into the local Maven repository with
`mvn clean install -DskipTests`, then add the dependency above to the application. The starter can
run without `spring-boot-starter-web` or `spring-tx`; those are optional integrations. Configure local
capture and storage:

```yaml
devscope:
  enabled: true
  mode: DEVELOPMENT
  service:
    name: orders-service
    environment: local
  storage:
    directory: ./devscope-data
  capture:
    include-request-bodies: false
    include-response-bodies: false
    include-sql-bind-values: false
    include-message-bodies: false
```

When `devscope.enabled` is false (or the mode is disabled), auto-configuration supplies the
zero-overhead no-op `DevScopeClient`; capture calls do not persist evidence.

### Register one business invariant

Register the existing registry contract as a Spring bean. This invariant allows only
`CREATED -> PAID` and `PAID -> SHIPPED` transitions for `order` entities:

```java
import io.devscope.api.invariant.ConsistencyModel;
import io.devscope.api.invariant.EnvironmentScope;
import io.devscope.api.invariant.InvariantMetadata;
import io.devscope.api.invariant.InvariantRegistry;
import io.devscope.api.invariant.Severity;
import io.devscope.invariants.engine.DefaultInvariantRegistry;
import io.devscope.invariants.families.StateTransitionInvariant;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Optional;
import java.util.Set;

@Configuration
class DevScopeInvariantConfiguration {
    @Bean
    InvariantRegistry invariantRegistry() {
        DefaultInvariantRegistry registry = new DefaultInvariantRegistry();
        registry.register(StateTransitionInvariant.builder()
            .id("order.transitions")
            .version("1")
            .description("Orders may transition only through the approved lifecycle")
            .metadata(new InvariantMetadata(
                "orders", Severity.ERROR,
                Set.of(EnvironmentScope.PRODUCTION_SAFE),
                ConsistencyModel.IMMEDIATE, Optional.empty()))
            .entityType("order")
            .allowedTransitions(Set.of(
                new StateTransitionInvariant.TransitionPair("CREATED", "PAID"),
                new StateTransitionInvariant.TransitionPair("PAID", "SHIPPED")))
            .build());
        return registry;
    }
}
```

Registration is explicit; DevScope does not scan the classpath or invent invariants.

### Capture and confirm persistence

Use `DevScopeClient.stateChange()` for a domain transition. Keep the admission receipt and use a
lifecycle listener only to signal persistence:

```java
private final ConcurrentMap<String, CompletableFuture<BundleLifecycleEvent>> persistedSignals
    = new ConcurrentHashMap<>();

// Register once during application setup. The callback only completes a signal.
devScopeClient.addBundleLifecycleListener(event -> {
    if (event.phase() == BundleLifecycleEvent.Phase.PERSISTED) {
        persistedSignals
            .computeIfAbsent(event.bundleId(), ignored -> new CompletableFuture<>())
            .complete(event);
    }
});

BundleAdmissionReceipt receipt = devScopeClient.stateChange()
    .entityType("order")
    .entityId(orderId)
    .previousState("CREATED")
    .newState("PAID")
    .operation("workflow.advance")
    .recordWithReceipt()
    .toCompletableFuture()
    .join();

if (receipt.status() != BundleAdmissionReceipt.Status.ACCEPTED) {
    throw new IllegalStateException("DevScope admission failed: " + receipt.status());
}
String bundleId = receipt.bundleId().orElseThrow();

// Run this wait and the investigation on an application-owned bounded executor.
BundleLifecycleEvent persisted = persistedSignals
    .computeIfAbsent(bundleId, ignored -> new CompletableFuture<>())
    .orTimeout(30, TimeUnit.SECONDS)
    .join();
```

For a bounded order-count check, related observations can be admitted synchronously as one
workflow bundle with `DevScopeClient.beginWorkflow(...)`. The application must declare the
expected population itself; `expected_items` is evidence supplied by the application, not a
count inferred by DevScope. The scope is synchronous and does not propagate across asynchronous
tasks:

```java
try (WorkflowScope workflow = devScopeClient.beginWorkflow("order.finalize")) {
    workflow.stateChange().entityType("order").entityId(orderId)
        .operation("order.finalize")
        .attribute("item_count", 2L)
        .attribute("order_id", orderId)
        .attribute("expected_items", 2L)
        .record();
    workflow.stateChange().entityType("order_item").entityId("item-1")
        .attribute("order_id", orderId).record();
    workflow.stateChange().entityType("order_item").entityId("item-2")
        .attribute("order_id", orderId).record();
    workflow.complete();
}
```

The attributes used by a domain invariant must be included in the configured privacy allowlist
(for example `item_count`, `order_id`, and `expected_items`). If admission removes an attribute,
the bundle is incomplete and a completeness-sensitive invariant remains `INCONCLUSIVE`.

Automatic evaluation, when configured with an explicit invariant registry, is bounded and
asynchronous. A workflow scope being complete means it was admitted to the collector; it does
not by itself mean that persistence or evaluation has finished. Retain the admission/lifecycle
signals and handle evaluator failure explicitly. The scope is deliberately not a cross-thread or
cross-bundle workflow abstraction.

`ACCEPTED` means only that the bundle entered the bounded queue. `PERSISTED` means the configured
write, index-publication and durability boundary completed. Lifecycle delivery is bounded and best
effort, so a timeout is an explicit failure to confirm persistence; it must not be treated as a
positive finding. Do not perform investigation synchronously inside the listener.

### Investigate the captured bundle

After `PERSISTED`, pass the exact receipt ID to the Spring-managed service:

```java
InvestigationResult result = investigations.investigate(
    InvestigationRequest.byBundleId(
        persisted.bundleId(), EnvironmentScope.PRODUCTION_SAFE));

System.out.println(result.report().orElseThrow());
```

After a restart, when the original receipt is unavailable, inject `EvidenceBundleCatalog` and
select a returned summary explicitly:

```java
BundleCatalogPage page = catalog.list(BundleCatalogRequest.firstPage(20));
BundleSummary selected = page.bundles().stream()
    .findFirst()
    .orElseThrow(() -> new IllegalStateException("No persisted bundle available"));

InvestigationResult result = investigations.investigate(
    InvestigationRequest.byBundleId(
        selected.bundleId(), EnvironmentScope.PRODUCTION_SAFE));
```

Catalog listing is bounded and cursor-paginated; stale cursors must be discarded and listing
restarted. Catalog metadata is intentionally limited, so selection is explicit rather than an
automatic business-event match.

### Understand the result

`InvestigationResult.outcome()` describes replay orchestration (`FOUND`, `NOT_FOUND`, or `FAILED`).
The invariant verdicts inside `result.evaluation()` have these meanings:

- `SATISFIED`: the supplied evidence supports the registered expectation. Continue normal
  investigation; this is not a guarantee about evidence outside the bundle.
- `VIOLATED`: the supplied evidence contradicts the expectation. Inspect the localized event,
  operation and supporting references; it is not, by itself, proof of root cause.
- `INCONCLUSIVE`: required evidence is missing, dropped, or otherwise uncertain. Preserve the
  completeness information and collect better evidence before concluding.
- `NOT_EVALUATED`: the rule was not applicable or an explicit exception/grace policy prevented a
  verdict. Check the reason code before treating it as success or failure.
- `CONTRADICTORY`: the evidence contains conflicting observations. Review the contradictory
  references; DevScope does not choose a causal explanation automatically.

The deterministic report also states missing evidence, completeness, localization, supported
mechanisms (if any), and that root cause remains undetermined unless an explicit mechanism is
supported.

### Important single-bundle boundary

Each `recordWithReceipt()` call creates a separate evidence bundle. Multiple capture calls are not
automatically grouped into one workflow, and the catalog does not infer business relevance.
Retaining receipts lets the application identify each individual bundle. This quickstart therefore
demonstrates single-bundle investigation only; it does not provide cross-bundle correctness or
automatic invariant discovery.

## Dependency and configuration

Add the existing starter:

```xml
<dependency>
  <groupId>io.devscope</groupId>
  <artifactId>devscope-spring-boot-starter</artifactId>
  <version>0.1.0-SNAPSHOT</version>
</dependency>
```

Minimal configuration uses the actual `DevScopeProperties` names:

```yaml
devscope:
  enabled: true
  mode: DEVELOPMENT
  service:
    name: orders-service
    environment: local
  storage:
    directory: ./devscope-data
  capture:
    include-request-bodies: false
    include-response-bodies: false
    include-sql-bind-values: false
    include-message-bodies: false
    jdbc:
      enabled: false
```

The starter auto-configures capture, `LocalEvidenceStore`, and the Spring-managed
`InvestigationService` only when an application `InvariantRegistry` is present. It does not create
an empty registry.

### Opt-in JDBC execution evidence

JDBC statement capture is disabled by default. To enable the v1 adapter for the only eligible
`DataSource`, configure:

```yaml
devscope:
  capture:
    jdbc:
      enabled: true
```

If an application has more than one `DataSource`, an explicit bean-name allowlist is required:

```yaml
devscope:
  capture:
    jdbc:
      enabled: true
      data-source-beans: [ordersDataSource]
```

The adapter observes standard `Statement`, `PreparedStatement`, and `CallableStatement` execution,
including batch and large-update variants. It records a bounded `DB_CLIENT` event with a deterministic
SQL fingerprint, operation class, duration, batch size where applicable, and success/failure outcome.
It never persists raw SQL, bind values, credentials, or SQL literals. A successful statement means
only that the JDBC call returned normally; it does not prove that a transaction committed. Commit,
rollback, and unknown transaction outcomes remain separate evidence.

The adapter is validated against H2 only. Universal JDBC-driver, ORM, reactive-driver, and vendor-
specific API compatibility is not claimed. Capture remains asynchronous, bounded, fail-open, and
subject to the existing collector loss accounting.

### Opt-in Spring Kafka execution evidence

Kafka instrumentation is disabled by default and is available only when Spring Kafka 3.3.1 (the
version aligned with Spring Boot 3.4.1) is present:

```yaml
devscope:
  capture:
    kafka:
      enabled: true
```

The adapter observes `KafkaTemplate` sends and Spring Kafka listener-container record/batch
execution. It records `MESSAGE_PUBLISH` attempt/completion events and `MESSAGE_CONSUME`
receive/completion events with bounded topic, partition, offset, outcome, duration, batch and
exception metadata. Explicit message-ID headers are tokenized with the configured identifier
tokenizer. Payloads, keys, credentials and arbitrary headers are never captured.

When multiple `KafkaTemplate` beans or listener targets are present, configure explicit bean-name
allowlists (`producer-template-beans` and `listener-beans`); DevScope never selects an arbitrary
producer. Existing producer futures, listener exceptions, error handlers, retry behavior and
acknowledgement timing are preserved. Listener success is not an offset-commit guarantee, and
producer acknowledgement is not consumer processing success. Kafka transaction commit evidence is
not currently observed.

The adapter is validated with an embedded Kafka broker using Kafka client 3.8.1. Generic Kafka
client, Kafka Streams, Schema Registry and broker-version compatibility are not claimed. Evidence
capture remains asynchronous, bounded and fail-open; collector saturation is represented through
the existing loss/completeness model. Cross-process producer-to-consumer investigation is not
supported by the single-bundle investigation API; shared message or trace identifiers establish
association only, not causality.

## Registering an invariant

Applications provide the existing registry contract as a Spring bean. For example:

```java
@Bean
InvariantRegistry invariantRegistry() {
    DefaultInvariantRegistry registry = new DefaultInvariantRegistry();
    registry.register(StateTransitionInvariant.builder()
        .id("order.transitions")
        .version("1")
        .description("Permitted order state transitions")
        .metadata(new InvariantMetadata(
            "orders",
            Severity.ERROR,
            Set.of(EnvironmentScope.PRODUCTION_SAFE),
            ConsistencyModel.IMMEDIATE,
            Optional.empty()))
        .entityType("order")
        .allowedTransitions(Set.of(
            new StateTransitionInvariant.TransitionPair("CREATED", "PAID"),
            new StateTransitionInvariant.TransitionPair("PAID", "SHIPPED")))
        .build());
    return registry;
}
```

The exact builder options should match the invariant's supported contract; registration is explicit
and there is no classpath scanning.

## Injecting the investigation service

```java
@Service
public class OrderDiagnostics {
    private final InvestigationService investigations;

    public OrderDiagnostics(InvestigationService investigations) {
        this.investigations = investigations;
    }

    public InvestigationResult investigate(String bundleId) {
        return investigations.investigate(
            InvestigationRequest.byBundleId(
                bundleId,
                EnvironmentScope.PRODUCTION_SAFE
            )
        );
    }
}
```

The service reuses the application-managed store. It does not open, close, replace or mutate a
second storage instance. Recovery warnings are returned separately from bundle completeness.

## Obtaining a replayable bundle ID

Applications can register a lifecycle listener without blocking the capture path:

```java
devScopeClient.addBundleLifecycleListener(event -> {
    switch (event.phase()) {
        case ACCEPTED -> log.info("DevScope queued bundle {}", event.bundleId());
        case PERSISTED -> {
            // Signal only. Do not investigate synchronously in this callback.
            persistedSignals
                .computeIfAbsent(event.bundleId(), ignored -> new CompletableFuture<>())
                .complete(event);
        }
        case FAILED, DROPPED -> log.warn(
            "DevScope bundle {} is unavailable: {}", event.bundleId(), event.phase());
    }
});

applicationExecutor.execute(() -> {
    try {
        BundleLifecycleEvent persisted = persistedSignals
            .computeIfAbsent(bundleId, ignored -> new CompletableFuture<>())
            .orTimeout(30, TimeUnit.SECONDS)
            .join();
        InvestigationResult result = investigations.investigate(
            InvestigationRequest.byBundleId(
                persisted.bundleId(), EnvironmentScope.PRODUCTION_SAFE));
        log.info("Investigation outcome: {}", result.outcome());
    } catch (TimeoutException | CompletionException ex) {
        log.warn("Bundle {} was not confirmed for investigation", bundleId, ex);
    }
});
```

For code that needs the bundle ID independently of listener delivery, use the admission receipt
on a capture builder:

```java
CompletionStage<BundleAdmissionReceipt> admission = devScopeClient.stateChange()
    .entityType("order").entityId(orderId)
    .previousState("CREATED").newState("PAID")
    .operation("workflow.advance")
    .recordWithReceipt();

admission.thenAccept(receipt -> {
    if (receipt.status() == BundleAdmissionReceipt.Status.ACCEPTED) {
        String bundleId = receipt.bundleId().orElseThrow();
        // The ID is admitted, not yet proven persisted. Wait for PERSISTED before investigating.
    }
});
```

The receipt is the independent ID handoff. It completes with `ACCEPTED` only after the containing
bundle enters the bounded storage queue; rejected admission completes without an ID. Lifecycle
listeners are delivered by one bounded daemon dispatcher thread and are best-effort notifications.
They never execute on the collector or storage-writer threads. Queue overflow is surfaced through
`CollectorHealthMetrics.Snapshot.lifecycleNotificationOverflows()` and does not change persistence
status or fabricate `DROPPED`.

Lifecycle callbacks should only signal persistence. Investigation must run on an application-owned
bounded executor with bounded waits and explicit timeout/failure handling. Applications should retain
the admission receipt independently because lifecycle notifications are best-effort.

`ACCEPTED` means only that the generated bundle entered the bounded storage queue. The ID is
safe to pass to `InvestigationService` only after `PERSISTED`, which is emitted after the existing
write, sync, index-publication and configured durability boundary completes. `FAILED` includes a failure summary;
`DROPPED` means the bundle was rejected or abandoned during shutdown. Listener callbacks are
best-effort and fail-open; exceptions from application listeners cannot affect capture or
persistence. No raw evidence or mutable storage object is exposed.

## Discovering persisted bundles

Applications can inject the read-only `EvidenceBundleCatalog` supplied by the starter. It reuses
the application-managed `LocalEvidenceStore`; it does not create, close, or replace a second store.

```java
@Service
public class BundleInvestigator {
    private final EvidenceBundleCatalog catalog;
    private final InvestigationService investigations;

    public BundleInvestigator(
        EvidenceBundleCatalog catalog,
        InvestigationService investigations
    ) {
        this.catalog = catalog;
        this.investigations = investigations;
    }

    public InvestigationResult investigateFirstPage() throws IOException {
        BundleCatalogPage page = catalog.list(BundleCatalogRequest.firstPage(20));
        BundleSummary summary = page.bundles().stream().findFirst()
            .orElseThrow(() -> new IllegalStateException("No catalog bundle available"));

        return investigations.investigate(
            InvestigationRequest.byBundleId(
                summary.bundleId(), EnvironmentScope.PRODUCTION_SAFE));
    }
}
```

Each `BundleSummary` contains only persisted metadata: `bundleId`, `createdAt`, `schemaVersion`,
the bundle's persisted `EvidenceCompleteness`, an `OptionalInt` exact `eventCount` when the live
index can establish it, and `BundleAvailability`. Availability is either `PERSISTED` or
`RECOVERED_REPLAYABLE`.

`PERSISTED` means the configured storage durability boundary completed. `RECOVERED_REPLAYABLE`
means that valid records were recovered and can be replayed after restart; it is not proof that the
records had reached the pre-crash durability boundary. The catalog never lists an indexed but
unconfirmed live bundle as `PERSISTED`.

Catalog pages are bounded by `BundleCatalogRequest` (limits 1 through 100) and use
`nextCursor`/`hasMore` for continuation:

```java
BundleCatalogPage page = catalog.list(BundleCatalogRequest.firstPage(20));
while (page.hasMore()) {
    page = catalog.list(new BundleCatalogRequest(20, page.nextCursor()));
}
```

Catalog ordering is deterministic by `(createdAt ASC, bundleId ASC)`. Cursors are versioned and
integrity-protected. A concurrent write or retention change publishes a new index generation;
continuing an older cursor then fails as stale instead of claiming an immutable multi-page snapshot.
Start a new listing in that case.

`BundleCatalogPage.completeness()` and `recoveryWarnings()` describe catalog enumeration, not the
completeness of an individual bundle. Recovery warnings can make a page `INCOMPLETE_RECOVERY`, and
retention can make it `INCOMPLETE_RETENTION`; they must not be attributed to every returned bundle.
Unavailable or closed storage fails explicitly. The catalog exposes no service, environment,
entity, operation, raw payload, or event attribute fields.

## Bundle IDs and replay

`LocalEvidenceStore.replayBundle(String bundleId)` remains deterministic and read-only for a known
ID. The catalog is the bounded discovery path for persisted or recovered-replayable bundle IDs;
the receipt/lifecycle-listener workflow remains the alternative for immediate application-driven
investigation. Querying by trace, transaction, correlation or entity still returns an
`EvidenceQueryResult`, not a replay-ready `EvidenceBundle`.

## Interpreting results

`InvestigationResult.outcome()` describes orchestration:

- `FOUND`: a bundle was replayed and evaluated; inspect the projection and report.
- `NOT_FOUND`: the requested ID has no replayable bundle; this is not a finding.
- `FAILED`: replay or evaluation failed; the failure must not be interpreted as persistence or a
  positive diagnostic result.

The projection status in the report is more specific:

- `OBSERVED_ONLY`: evidence was observed, but no invariant-localized finding was established.
- `LOCALIZED`: an invariant result identifies relevant event, operation or entity evidence.
- `INCONCLUSIVE`: missing, dropped, contradictory or otherwise incomplete evidence prevents a
  stronger conclusion.
- `VIOLATED`: a violation exists but localization was unavailable.
- `MECHANISM_SUPPORTED`: an explicitly supported mechanism was observed, such as an explicit async
  causal relationship or transaction rollback.

Evidence completeness reports missing sources, dropped events, queue overflow, sampling,
redaction/truncation and snapshot completeness. Recovery warnings describe storage recovery
conditions; neither category proves that an unobserved event never occurred.

## Privacy and unsupported claims

Reports resolve only allowlisted event attributes. Raw request, response, message and SQL bind
payloads are disabled by default. Shared identifiers establish association only. A report states
that root cause is undetermined unless the persisted evidence supports an explicit mechanism.

## Current limitations

- No CLI, HTTP endpoint, dashboard or JSON export.
- No automatic invariant discovery.
- Lifecycle notifications are not a durable event log; applications must retain admission receipts.
- Catalog cursors are invalidated by concurrent index publication rather than providing an
  indefinitely retained immutable snapshot.
- Recovery cannot prove the pre-crash durability of records recovered from an unsealed segment.
- No claim of production readiness or complete cold-start investigation workflow.
- Application shutdown, queue loss and recovery warnings can make a result incomplete; callers must
  preserve the returned completeness and warning data.
