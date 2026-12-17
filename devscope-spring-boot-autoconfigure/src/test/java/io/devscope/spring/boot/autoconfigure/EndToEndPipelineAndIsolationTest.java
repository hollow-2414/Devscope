package io.devscope.spring.boot.autoconfigure;

import io.devscope.api.capture.DevScopeClient;
import io.devscope.api.capture.DevScopeObserved;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.invariant.ConsistencyModel;
import io.devscope.api.invariant.EnvironmentScope;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.InvariantEvaluationResult;
import io.devscope.api.invariant.InvariantMetadata;
import io.devscope.api.invariant.Severity;
import io.devscope.core.id.UuidIdGenerator;
import io.devscope.core.privacy.DefaultRedactionPolicy;
import io.devscope.core.privacy.AttributeAllowlist;
import io.devscope.core.time.SystemEvidenceClock;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.invariants.diagnostics.DiagnosticProjector;
import io.devscope.invariants.diagnostics.DiagnosticReportRenderer;
import io.devscope.invariants.engine.DefaultInvariantRegistry;
import io.devscope.invariants.engine.EngineEvaluationSummary;
import io.devscope.invariants.engine.EvaluationEngineConfig;
import io.devscope.invariants.engine.InvariantEngine;
import io.devscope.invariants.families.StateTransitionInvariant;
import io.devscope.spring.boot.autoconfigure.async.DevScopeTaskDecorator;
import io.devscope.spring.boot.autoconfigure.capture.AsyncBatchingEvidenceCollector;
import io.devscope.spring.boot.autoconfigure.capture.CollectorHealthMetrics;
import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;
import io.devscope.spring.boot.autoconfigure.config.DevScopeAopAndAsyncAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeProperties;
import io.devscope.spring.boot.autoconfigure.config.DevScopeTransactionAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeWebAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.context.ExecutionScope;
import io.devscope.spring.boot.autoconfigure.context.ExecutionScopeHolder;
import io.devscope.storage.bundle.LocalEvidenceStore;
import io.devscope.storage.config.StorageConfig;
import io.devscope.storage.query.EvidenceQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
    classes = EndToEndPipelineAndIsolationTest.TestApp.class,
    properties = {
        "devscope.enabled=true",
        "devscope.service.name=checkout-svc"
    }
)
class EndToEndPipelineAndIsolationTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) {
        registry.add("devscope.storage.directory", () -> tempDir.toString());
    }

    @Autowired
    ObservedWorkflowService workflowService;

    @Autowired
    TaskDecorator taskDecorator;

    @Autowired
    AsyncBatchingEvidenceCollector collector;

    @Autowired
    LocalEvidenceStore store;

    @Test
    void endToEndObservedAsyncTxAndStage2Replay() throws Exception {
        assertThat(taskDecorator).isInstanceOf(DevScopeTaskDecorator.class);

        ExecutionScope root = new ExecutionScope(
            Optional.of("0123456789abcdef0123456789abcdef"),
            Optional.of("1111222233334444"),
            Optional.empty(),
            Optional.of("corr-e2e-1"),
            Optional.empty()
        );
        ExecutionScopeHolder.pushScope(root);
        try {
            // Valid workflow: CREATED -> PAID -> SHIPPED
            workflowService.advanceOrder("order-ok", "CREATED", "PAID");
            workflowService.advanceOrder("order-ok", "PAID", "SHIPPED");

            // Violating workflow: CREATED -> SHIPPED (skips PAID)
            workflowService.advanceOrder("order-bad", "CREATED", "SHIPPED");

            // Failing @DevScopeObserved method: emits SERVICE_OPERATION FAILURE and rethrows
            assertThatThrownBy(() -> workflowService.failingStep("order-ok"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");

            // Async task decorated with DevScopeTaskDecorator inherits traceId & correlationId
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                CountDownLatch latch = new CountDownLatch(1);
                executor.submit(taskDecorator.decorate(() -> {
                    workflowService.asyncAudit("order-ok");
                    latch.countDown();
                }));
                assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                executor.shutdownNow();
            }
        } finally {
            ExecutionScopeHolder.popScope();
            assertThat(ExecutionScopeHolder.isEmpty()).isTrue();
        }

        collector.flushNow();
        store.flushAndSync();

        List<EvidenceEvent> stored = store.query(EvidenceQuery.builder().limit(200).build()).events();
        assertThat(stored.stream().filter(e -> e.eventType() == EventType.SERVICE_OPERATION))
            .anyMatch(e -> e.operation().name().equals("workflow.advance")
                && e.operation().outcome() == Outcome.SUCCESS)
            .anyMatch(e -> e.operation().name().equals("ObservedWorkflowService.failingStep")
                && e.operation().outcome() == Outcome.FAILURE
                && e.attributes().containsKey("exception.type"))
            .anyMatch(e -> e.operation().name().equals("ObservedWorkflowService.asyncAudit")
                && e.execution().traceId().map("0123456789abcdef0123456789abcdef"::equals).orElse(false)
                && e.execution().correlationId().map("corr-e2e-1"::equals).orElse(false));

        // Replay through Stage 2 InvariantEngine
        EvidenceCompleteness completeMeta = EvidenceCompleteness.builder()
            .stateSnapshotComplete(true)
            .transactionBoundaryKnown(true)
            .correlationKnown(true)
            .build();
        EvidenceBundle okBundle = new EvidenceBundle(
            "1",
            "bundle-ok",
            new SystemEvidenceClock().now(),
            stored.stream()
                .filter(e -> e.eventType() == EventType.DOMAIN_STATE_CHANGE
                    && e.execution().entityId().map("order-ok"::equals).orElse(false))
                .toList(),
            completeMeta
        );
        EvidenceBundle badBundle = new EvidenceBundle(
            "1",
            "bundle-bad",
            new SystemEvidenceClock().now(),
            stored.stream()
                .filter(e -> e.eventType() == EventType.DOMAIN_STATE_CHANGE
                    && e.execution().entityId().map("order-bad"::equals).orElse(false))
                .toList(),
            completeMeta
        );

        StateTransitionInvariant invariant = StateTransitionInvariant.builder()
            .id("order-lifecycle")
            .version("1")
            .description("Orders must transition CREATED -> PAID -> SHIPPED")
            .metadata(new InvariantMetadata(
                "core",
                Severity.ERROR,
                Set.of(EnvironmentScope.TEST),
                ConsistencyModel.IMMEDIATE,
                Optional.empty()
            ))
            .entityType("order")
            .allowedTransitions(Set.of(
                new StateTransitionInvariant.TransitionPair("CREATED", "PAID"),
                new StateTransitionInvariant.TransitionPair("PAID", "SHIPPED")
            ))
            .boundary(EvaluationBoundary.IMMEDIATE_EVENT)
            .build();

        DefaultInvariantRegistry registry = new DefaultInvariantRegistry();
        registry.register(invariant);

        InvariantEngine engine = new InvariantEngine(
            EvaluationEngineConfig.defaults(),
            new SystemEvidenceClock(),
            new UuidIdGenerator()
        );

        EngineEvaluationSummary okSummary = engine.evaluate(okBundle, registry, EnvironmentScope.TEST);
        assertThat(okSummary.aggregateStatus()).isEqualTo(EvaluationStatus.SATISFIED);

        EngineEvaluationSummary badSummary = engine.evaluate(badBundle, registry, EnvironmentScope.TEST);
        assertThat(badSummary.aggregateStatus()).isEqualTo(EvaluationStatus.VIOLATED);
    }

    @Test
    void replayedOrderEvidenceProducesEquivalentLocalizedDiagnosticProjection() throws Exception {
        ExecutionScopeHolder.pushScope(new ExecutionScope(
            Optional.of("abcdefabcdefabcdefabcdefabcdefab"),
            Optional.of("2222333344445555"),
            Optional.empty(),
            Optional.of("investigation-correlation"),
            Optional.empty()
        ));
        try {
            workflowService.advanceOrder("investigation-ok", "CREATED", "PAID");
            workflowService.advanceOrder("investigation-ok", "PAID", "SHIPPED");
            workflowService.advanceOrder("investigation-bad", "CREATED", "SHIPPED");
        } finally {
            ExecutionScopeHolder.popScope();
        }

        collector.flushNow();
        store.flushAndSync();

        List<EvidenceEvent> capturedTransitions = store.query(EvidenceQuery.builder().limit(500).build())
            .events().stream()
            .filter(event -> event.eventType() == EventType.DOMAIN_STATE_CHANGE)
            .filter(event -> event.execution().entityId()
                .map(id -> id.equals("investigation-ok") || id.equals("investigation-bad"))
                .orElse(false))
            .toList();
        assertThat(capturedTransitions).hasSize(3);

        // Use a deterministic test-only bundle ID and fresh event IDs. Collector-created bundle
        // IDs are intentionally opaque and are not part of the query result contract.
        List<EvidenceEvent> fixtureEvents = capturedTransitions.stream()
            .map(event -> copyWithId(event, "investigation-" + event.eventId()))
            .toList();
        EvidenceBundle fixture = new EvidenceBundle(
            "1",
            "investigation-order-replay",
            fixtureEvents.get(0).timing().observedAt(),
            fixtureEvents,
            EvidenceCompleteness.builder()
                .stateSnapshotComplete(true)
                .transactionBoundaryKnown(true)
                .correlationKnown(true)
                .build()
        );
        assertThat(store.submitBundle(fixture))
            .isEqualTo(LocalEvidenceStore.EnqueueResult.ACCEPTED_IN_QUEUE);
        store.flushAndSync();

        StateTransitionInvariant invariant = StateTransitionInvariant.builder()
            .id("investigation.order.state")
            .version("1")
            .description("Orders must follow the approved lifecycle")
            .metadata(new InvariantMetadata(
                "investigation",
                Severity.ERROR,
                Set.of(EnvironmentScope.TEST),
                ConsistencyModel.IMMEDIATE,
                Optional.empty()
            ))
            .entityType("order")
            .allowedTransitions(Set.of(
                new StateTransitionInvariant.TransitionPair("CREATED", "PAID"),
                new StateTransitionInvariant.TransitionPair("PAID", "SHIPPED")
            ))
            .boundary(EvaluationBoundary.IMMEDIATE_EVENT)
            .build();
        DefaultInvariantRegistry registry = new DefaultInvariantRegistry();
        registry.register(invariant);

        EvidenceBundle replayed = store.replayBundle(fixture.bundleId()).orElseThrow();
        EngineEvaluationSummary directSummary = evaluateWithStableIds(fixture, registry);
        EngineEvaluationSummary replayedSummary = evaluateWithStableIds(replayed, registry);
        assertThat(replayedSummary.aggregateStatus()).isEqualTo(directSummary.aggregateStatus());
        assertThat(replayedSummary.results()).hasSameSizeAs(directSummary.results());
        for (int i = 0; i < directSummary.results().size(); i++) {
            InvariantEvaluationResult expected = directSummary.results().get(i);
            InvariantEvaluationResult actual = replayedSummary.results().get(i);
            assertThat(actual.invariantId()).isEqualTo(expected.invariantId());
            assertThat(actual.invariantVersion()).isEqualTo(expected.invariantVersion());
            assertThat(actual.scope()).isEqualTo(expected.scope());
            assertThat(actual.status()).isEqualTo(expected.status());
            assertThat(actual.reasonCode()).isEqualTo(expected.reasonCode());
            assertThat(actual.explanation()).isEqualTo(expected.explanation());
            assertThat(actual.supportingEventIds()).isEqualTo(expected.supportingEventIds());
            assertThat(actual.contradictingEventIds()).isEqualTo(expected.contradictingEventIds());
            assertThat(actual.missingEvidence()).isEqualTo(expected.missingEvidence());
        }

        DiagnosticProjector projector = new DiagnosticProjector();
        DiagnosticProjector.Projection directProjection = projector.project(
            fixture, directSummary.results()
        );
        DiagnosticProjector.Projection replayedProjection = projector.project(
            replayed, replayedSummary.results()
        );
        assertThat(replayedProjection.status()).isEqualTo(directProjection.status());
        assertThat(replayedProjection.localization()).isEqualTo(directProjection.localization());
        assertThat(replayedProjection.supportedMechanisms()).isEqualTo(directProjection.supportedMechanisms());
        assertThat(replayedProjection.contradictingEventIds()).isEqualTo(directProjection.contradictingEventIds());
        assertThat(replayedProjection.missingEvidence()).isEqualTo(directProjection.missingEvidence());
        assertThat(replayedProjection.supportingEventIds()).isEqualTo(directProjection.supportingEventIds());
        assertThat(replayedProjection.status()).isEqualTo(DiagnosticProjector.Status.LOCALIZED);
        assertThat(replayedProjection.localization().eventId()).isPresent();
        assertThat(replayedProjection.localization().operationName())
            .hasValue("workflow.advance");
        assertThat(replayedProjection.supportingEventIds())
            .isEqualTo(replayedProjection.supportingEventIds().stream().sorted().toList());
        assertThat(replayedProjection.localization().eventId())
            .isPresent()
            .hasValue(replayedSummary.results().stream()
                .filter(result -> result.status() == EvaluationStatus.VIOLATED)
                .findFirst().orElseThrow().supportingEventIds().get(0));
        assertThat(replayedProjection.supportedMechanisms()).isEmpty();
        assertThat(replayedProjection.missingEvidence()).isEmpty();

        DiagnosticReportRenderer renderer = new DiagnosticReportRenderer();
        String invalidReport = renderer.render(replayedProjection, replayed);
        assertThat(invalidReport).contains(
            "Finding status: LOCALIZED",
            "investigation.order.state v1",
            "verdict=VIOLATED",
            "entity: order/investigation-bad",
            "operation: workflow.advance",
            "newState=SHIPPED",
            "Root cause is undetermined",
            "Supported mechanisms:\n- none established by explicit evidence"
        );
        assertThat(invalidReport).doesNotContain("ASYNC_TASK_FAILURE_OBSERVED");

        EvidenceBundle validFixture = new EvidenceBundle(
            fixture.schemaVersion(),
            "investigation-order-valid",
            fixture.createdAt(),
            fixture.events().stream()
                .filter(event -> event.execution().entityId()
                    .map("investigation-ok"::equals).orElse(false))
                .toList(),
            fixture.completeness()
        );
        EngineEvaluationSummary validSummary = evaluateWithStableIds(validFixture, registry);
        DiagnosticProjector.Projection validProjection = projector.project(
            validFixture, validSummary.results()
        );
        String validReport = renderer.render(validProjection, validFixture);
        assertThat(validSummary.aggregateStatus()).isEqualTo(EvaluationStatus.SATISFIED);
        assertThat(validReport).contains("Finding status: OBSERVED_ONLY", "verdict=SATISFIED");
        assertThat(validReport).doesNotContain("verdict=VIOLATED");

        assertThat(replayedSummary.results())
            .filteredOn(result -> result.scope().entityId().map("investigation-bad"::equals).orElse(false))
            .extracting(InvariantEvaluationResult::status)
            .containsExactly(EvaluationStatus.VIOLATED);

        EvidenceBundle incompleteFixture = new EvidenceBundle(
            fixture.schemaVersion(),
            "investigation-order-incomplete",
            fixture.createdAt(),
            fixture.events(),
            EvidenceCompleteness.builder()
                .droppedEventCount(1)
                .stateSnapshotComplete(false)
                .transactionBoundaryKnown(true)
                .correlationKnown(true)
                .build()
        );
        EngineEvaluationSummary incompleteSummary = evaluateWithStableIds(incompleteFixture, registry);
        assertThat(incompleteSummary.results())
            .extracting(InvariantEvaluationResult::status)
            .containsOnly(EvaluationStatus.INCONCLUSIVE);
        DiagnosticProjector.Projection incompleteProjection = projector.project(
            incompleteFixture, incompleteSummary.results()
        );
        assertThat(incompleteProjection.status()).isEqualTo(DiagnosticProjector.Status.INCONCLUSIVE);
        assertThat(incompleteProjection.supportedMechanisms()).isEmpty();
        String incompleteReport = renderer.render(incompleteProjection, incompleteFixture);
        assertThat(incompleteReport).contains(
            "Finding status: INCONCLUSIVE",
            "missing evidence:",
            "evidence.loss",
            "The available evidence is insufficient for a stronger conclusion",
            "Root cause is undetermined"
        );
        assertThat(incompleteReport).doesNotContain("event never occurred");
    }

    private static EngineEvaluationSummary evaluateWithStableIds(
        EvidenceBundle bundle,
        DefaultInvariantRegistry registry
    ) {
        AtomicInteger evaluationId = new AtomicInteger(1);
        return new InvariantEngine(
            EvaluationEngineConfig.defaults(),
            new SystemEvidenceClock(),
            () -> "investigation-eval-" + evaluationId.getAndIncrement()
        ).evaluate(bundle, registry, EnvironmentScope.TEST);
    }

    private static EvidenceEvent copyWithId(EvidenceEvent source, String eventId) {
        return EvidenceEvent.builder()
            .schemaVersion(source.schemaVersion())
            .eventId(eventId)
            .eventType(source.eventType())
            .timing(source.timing())
            .service(source.service())
            .execution(source.execution())
            .operation(source.operation())
            .attributes(source.attributes())
            .provenance(source.provenance())
            .relationships(source.relationships())
            .eventCompleteness(source.eventCompleteness())
            .missingFields(source.missingFields())
            .build();
    }

    @Test
    void queueOverflowStorageFailureAndBoundedShutdownDoNotDisruptBusinessRequests(@TempDir Path isolatedDir) throws Exception {
        SystemEvidenceClock clock = new SystemEvidenceClock();
        UuidIdGenerator idGen = new UuidIdGenerator();
        LocalEvidenceStore closedStore = LocalEvidenceStore.open(
            StorageConfig.builder(isolatedDir).build(),
            clock
        );
        // Close store immediately to simulate storage failure
        closedStore.close();

        CollectorHealthMetrics metrics = new CollectorHealthMetrics();
        AsyncBatchingEvidenceCollector smallCollector = new AsyncBatchingEvidenceCollector(
            2,
            2,
            Duration.ofMillis(50),
            Duration.ofMillis(250),
            closedStore,
            clock,
            idGen,
            metrics
        );
        smallCollector.start();
        try {
            DevScopeProperties props = new DevScopeProperties();
            props.setEnabled(true);
            props.getService().setName("test-svc");
            DefaultDevScopeClient isolatedClient = new DefaultDevScopeClient(
                props,
                smallCollector,
                new DefaultRedactionPolicy(new AttributeAllowlist(Set.of()), Set.of(), null, 256),
                null,
                clock,
                idGen,
                idGen.newEventId()
            );

            for (int i = 0; i < 50; i++) {
                isolatedClient.operation("op-" + i).outcome(Outcome.SUCCESS).record();
            }

            smallCollector.flushNow();
        } finally {
            long start = System.nanoTime();
            smallCollector.stop();
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            assertThat(elapsedMs).isLessThan(1500L);
        }

        CollectorHealthMetrics.Snapshot snapshot = metrics.snapshot();
        assertThat(snapshot.totalCollectorDrops()).isGreaterThan(0L);
        assertThat(snapshot.collectorDroppedQueueFull()
            + snapshot.collectorDroppedShuttingDown()
            + snapshot.collectorInvalidOrFailed()
            + snapshot.collectorDroppedOnShutdown()
            + snapshot.totalStorageRejections()).isEqualTo(snapshot.totalCollectorDrops());
    }

    @Configuration
    @ImportAutoConfiguration({
        DevScopeAutoConfiguration.class,
        DevScopeWebAutoConfiguration.class,
        DevScopeTransactionAutoConfiguration.class,
        DevScopeAopAndAsyncAutoConfiguration.class
    })
    static class TestApp {

        @Bean
        TestTxManager transactionManager() {
            return new TestTxManager();
        }

        @Bean
        ObservedWorkflowService observedWorkflowService(DevScopeClient client, TestTxManager txManager) {
            return new ObservedWorkflowService(client, txManager);
        }
    }

    static class ObservedWorkflowService {
        private final DevScopeClient client;
        private final TransactionTemplate txTemplate;

        ObservedWorkflowService(DevScopeClient client, TestTxManager txManager) {
            this.client = client;
            this.txTemplate = new TransactionTemplate(txManager);
        }

        @DevScopeObserved("workflow.advance")
        public void advanceOrder(String orderId, String fromState, String toState) {
            txTemplate.executeWithoutResult(status ->
                client.stateChange()
                    .entityType("order")
                    .entityId(orderId)
                    .operation("workflow.advance")
                    .previousState(fromState)
                    .newState(toState)
                    .record()
            );
        }

        @DevScopeObserved
        public void failingStep(String orderId) {
            throw new IllegalStateException("boom");
        }

        @DevScopeObserved
        public void asyncAudit(String orderId) {
            client.operation("audit.check").entityType("order").entityId(orderId).outcome(Outcome.SUCCESS).record();
        }
    }

    static class TestTxManager extends AbstractPlatformTransactionManager {

        @Override
        protected Object doGetTransaction() {
            TxHandle existing = (TxHandle) TransactionSynchronizationManager.getResource(this);
            return existing != null ? existing : new TxHandle();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            ((TxHandle) transaction).active = true;
            TransactionSynchronizationManager.bindResource(this, transaction);
        }

        @Override
        protected Object doSuspend(Object transaction) {
            TransactionSynchronizationManager.unbindResourceIfPossible(this);
            return transaction;
        }

        @Override
        protected void doResume(Object transaction, Object suspendedResources) {
            TransactionSynchronizationManager.bindResource(this, suspendedResources);
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return ((TxHandle) transaction).active;
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            ((TxHandle) transaction).active = false;
            TransactionSynchronizationManager.unbindResourceIfPossible(this);
        }

        private static class TxHandle {
            boolean active;
        }
    }
}
