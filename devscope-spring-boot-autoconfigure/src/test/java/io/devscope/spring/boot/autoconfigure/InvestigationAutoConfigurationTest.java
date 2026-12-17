package io.devscope.spring.boot.autoconfigure;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.invariant.ConsistencyModel;
import io.devscope.api.invariant.EnvironmentScope;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvaluationReasonCode;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.EvidenceRequirements;
import io.devscope.api.invariant.Invariant;
import io.devscope.api.invariant.InvariantEvaluationContext;
import io.devscope.api.invariant.InvariantEvaluationResult;
import io.devscope.api.invariant.InvariantMetadata;
import io.devscope.api.invariant.InvariantRegistry;
import io.devscope.api.invariant.ScopeIdentity;
import io.devscope.api.invariant.Severity;
import io.devscope.core.time.FixedEvidenceClock;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.ExecutionContext;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;
import io.devscope.invariants.engine.DefaultInvariantRegistry;
import io.devscope.invariants.engine.InvariantEngine;
import io.devscope.invariants.investigation.InvestigationEvidenceSource;
import io.devscope.invariants.investigation.InvestigationResult;
import io.devscope.invariants.investigation.InvestigationService;
import io.devscope.spring.boot.autoconfigure.config.DevScopeAutoConfiguration;
import io.devscope.storage.bundle.LocalEvidenceStore;
import io.devscope.storage.query.EvidenceQuery;
import io.devscope.storage.query.EvidenceBundleCatalog;
import io.devscope.storage.query.BundleCatalogRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class InvestigationAutoConfigurationTest {
    private static final Instant NOW = Instant.parse("2026-12-10T10:00:00Z");

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(DevScopeAutoConfiguration.class));

    @TempDir
    Path tempDir;

    @Test
    void requiredBeansPresentMakesInvestigationServiceInjectable() {
        contextRunner
            .withPropertyValues("devscope.enabled=true", "devscope.storage.directory=" + directory())
            .withBean(InvariantRegistry.class, this::registry)
            .run(ctx -> {
                assertThat(ctx).hasSingleBean(InvariantEngine.class);
                assertThat(ctx).hasSingleBean(InvestigationService.class);
                assertThat(ctx).hasSingleBean(EvidenceBundleCatalog.class);
            });
    }

    @Test
    void catalogReusesManagedStoreAndListsPersistedBundle() {
        contextRunner
            .withPropertyValues("devscope.enabled=true", "devscope.storage.directory=" + directory())
            .withBean(InvariantRegistry.class, this::registry)
            .run(ctx -> {
                LocalEvidenceStore store = ctx.getBean(LocalEvidenceStore.class);
                EvidenceBundleCatalog catalog = ctx.getBean(EvidenceBundleCatalog.class);
                assertThat(catalog).isSameAs(store.bundleCatalog());
                assertThat(store.submitBundle(bundle())).isEqualTo(LocalEvidenceStore.EnqueueResult.ACCEPTED_IN_QUEUE);
                try {
                    store.flushAndSync();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                assertThat(catalog.list(BundleCatalogRequest.firstPage(10)).bundles())
                    .extracting(summary -> summary.bundleId()).containsExactly("bundle-1");
            });
    }

    @Test
    void applicationProvidedCatalogBacksOffDefault() {
        EvidenceBundleCatalog supplied = Mockito.mock(EvidenceBundleCatalog.class);
        contextRunner
            .withPropertyValues("devscope.enabled=true", "devscope.storage.directory=" + directory())
            .withBean(InvariantRegistry.class, this::registry)
            .withBean(EvidenceBundleCatalog.class, () -> supplied)
            .run(ctx -> assertThat(ctx.getBean(EvidenceBundleCatalog.class)).isSameAs(supplied));
    }

    @Test
    void applicationRegistryIsUsedForReplayAndReportAndStoreRemainsUsable() {
        contextRunner
            .withPropertyValues("devscope.enabled=true", "devscope.storage.directory=" + directory())
            .withBean(InvariantRegistry.class, this::registry)
            .run(ctx -> {
                LocalEvidenceStore store = ctx.getBean(LocalEvidenceStore.class);
                assertThat(store.submitBundle(bundle())).isEqualTo(LocalEvidenceStore.EnqueueResult.ACCEPTED_IN_QUEUE);
                try {
                    store.flushAndSync();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }

                InvestigationResult result = ctx.getBean(InvestigationService.class).investigate(
                    io.devscope.invariants.investigation.InvestigationRequest.byBundleId(
                        "bundle-1", EnvironmentScope.PRODUCTION_SAFE
                    )
                );

                assertThat(result.outcome()).isEqualTo(InvestigationResult.Outcome.FOUND);
                assertThat(result.evaluation()).get().extracting(summary -> summary.results().get(0).invariantId())
                    .isEqualTo("spring.order");
                assertThat(result.report()).get().asString().contains("workflow.advance", "event-1");
                assertThat(store.query(EvidenceQuery.builder().limit(10).build()).events())
                    .extracting(EvidenceEvent::eventId).containsExactly("event-1");
            });
    }

    @Test
    void missingRegistryDoesNotExposeMisleadingInvestigationService() {
        contextRunner
            .withPropertyValues("devscope.enabled=true", "devscope.storage.directory=" + directory())
            .run(ctx -> assertThat(ctx).doesNotHaveBean(InvestigationService.class));
    }

    @Test
    void applicationProvidedServiceBacksOffDefault() {
        InvestigationService supplied = new InvestigationService(
            ignored -> InvestigationEvidenceSource.Replay.notFound(List.of()),
            registry(),
            new InvariantEngine(
                io.devscope.invariants.engine.EvaluationEngineConfig.defaults(),
                new FixedEvidenceClock(NOW),
                () -> "id"
            )
        );
        contextRunner
            .withPropertyValues("devscope.enabled=true", "devscope.storage.directory=" + directory())
            .withBean(InvariantRegistry.class, this::registry)
            .withBean(InvestigationService.class, () -> supplied)
            .run(ctx -> assertThat(ctx.getBean(InvestigationService.class)).isSameAs(supplied));
    }

    @Test
    void recoveryWarningsFromManagedStoreAreReturned() throws Exception {
        LocalEvidenceStore store = Mockito.mock(LocalEvidenceStore.class);
        Mockito.when(store.replayBundle("bundle-1")).thenReturn(Optional.of(bundle()));
        Mockito.when(store.recoveryWarnings()).thenReturn(List.of(
            new io.devscope.storage.segment.SegmentRecovery.RecoveryWarning(
                1L, "segment-1.dse", "truncated tail"
            )
        ));

        contextRunner
            .withPropertyValues("devscope.enabled=true", "devscope.storage.directory=" + directory())
            .withBean(LocalEvidenceStore.class, () -> store)
            .withBean(InvariantRegistry.class, this::registry)
            .run(ctx -> {
                InvestigationResult result = ctx.getBean(InvestigationService.class).investigate(
                    io.devscope.invariants.investigation.InvestigationRequest.byBundleId(
                        "bundle-1", EnvironmentScope.PRODUCTION_SAFE
                    )
                );
                assertThat(result.recoveryWarnings())
                    .containsExactly("RecoveryWarning[segmentId=1, segmentFile=segment-1.dse, message=truncated tail]");
            });
    }

    @Test
    void disabledCaptureDoesNotCreateInvestigationService() {
        contextRunner.run(ctx -> assertThat(ctx).doesNotHaveBean(InvestigationService.class));
    }

    private String directory() {
        return tempDir.toString().replace("\\", "/");
    }

    private InvariantRegistry registry() {
        DefaultInvariantRegistry registry = new DefaultInvariantRegistry();
        registry.register(new FixedInvariant());
        return registry;
    }

    private static EvidenceBundle bundle() {
        return new EvidenceBundle("1", "bundle-1", NOW, List.of(event()), EvidenceCompleteness.builder().build());
    }

    private static EvidenceEvent event() {
        return EvidenceEvent.builder()
            .eventId("event-1")
            .eventType(EventType.SERVICE_OPERATION)
            .timing(new TimestampInfo(NOW, ClockSource.SYSTEM, Optional.empty(), Optional.of(1L), Optional.of(1L)))
            .service(new ServiceIdentity("orders", Optional.empty(), Optional.empty(), Optional.empty()))
            .execution(ExecutionContext.builder().entityType("order").entityId("order-1").build())
            .operation(new OperationInfo("workflow.advance", OperationKind.INTERNAL, Outcome.SUCCESS))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.STARTER_HOOK, "test", "1"))
            .build();
    }

    private static final class FixedInvariant implements Invariant {
        @Override public String id() { return "spring.order"; }
        @Override public String version() { return "1"; }
        @Override public String description() { return "Spring integration test invariant"; }
        @Override public InvariantMetadata metadata() {
            return new InvariantMetadata("test", Severity.INFO,
                Set.of(EnvironmentScope.TEST, EnvironmentScope.STAGING, EnvironmentScope.PRODUCTION_SAFE),
                ConsistencyModel.IMMEDIATE, Optional.empty());
        }
        @Override public EvidenceRequirements requirements() { return EvidenceRequirements.builder().build(); }
        @Override public List<InvariantEvaluationResult> evaluate(InvariantEvaluationContext context) {
            return List.of(new InvariantEvaluationResult(
                "evaluation-1", id(), version(), NOW,
                new ScopeIdentity(Optional.of("order"), Optional.of("order-1"),
                    Optional.empty(), Optional.empty(), EvaluationBoundary.BUNDLE_WINDOW),
                EvaluationBoundary.BUNDLE_WINDOW, EvaluationStatus.SATISFIED,
                EvaluationReasonCode.PREDICATE_SATISFIED, "Order transition is valid",
                List.of("event-1"), List.of(), Set.of(), 0L
            ));
        }
    }
}
