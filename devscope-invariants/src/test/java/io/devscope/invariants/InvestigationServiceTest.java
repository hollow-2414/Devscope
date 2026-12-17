package io.devscope.invariants;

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
import io.devscope.core.id.UuidIdGenerator;
import io.devscope.core.time.FixedEvidenceClock;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.ExecutionContext;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;
import io.devscope.invariants.diagnostics.DiagnosticProjector;
import io.devscope.invariants.engine.EvaluationEngineConfig;
import io.devscope.invariants.engine.InvariantEngine;
import io.devscope.invariants.engine.DefaultInvariantRegistry;
import io.devscope.invariants.investigation.InvestigationEvidenceSource;
import io.devscope.invariants.investigation.InvestigationRequest;
import io.devscope.invariants.investigation.InvestigationResult;
import io.devscope.invariants.investigation.InvestigationService;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InvestigationServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-10T10:00:00Z");

    @Test
    void satisfiedBundleProducesReportAndLeavesSourceOwned() {
        AtomicBoolean replayed = new AtomicBoolean();
        InvestigationService service = serviceWith(
            bundle -> {
                replayed.set(true);
                return InvestigationEvidenceSource.Replay.found(bundle(), List.of());
            }, result(EvaluationStatus.SATISFIED, EvaluationReasonCode.PREDICATE_SATISFIED, List.of())
        );

        InvestigationResult result = service.investigate(request());

        assertThat(result.outcome()).isEqualTo(InvestigationResult.Outcome.FOUND);
        assertThat(result.evaluation()).get().extracting(summary -> summary.aggregateStatus())
            .isEqualTo(EvaluationStatus.SATISFIED);
        assertThat(result.report()).get().asString().contains("Finding status:", "SATISFIED");
        assertThat(replayed).isTrue();
    }

    @Test
    void violatedBundleIncludesLocalizedEventAndOperation() {
        InvestigationService service = serviceWith(
            ignored -> InvestigationEvidenceSource.Replay.found(bundle(), List.of()),
            result(EvaluationStatus.VIOLATED, EvaluationReasonCode.PREDICATE_VIOLATED, List.of("event-1"))
        );

        InvestigationResult result = service.investigate(request());

        assertThat(result.projection()).get().satisfies(projection -> {
            assertThat(projection.status()).isEqualTo(DiagnosticProjector.Status.LOCALIZED);
            assertThat(projection.localization().eventId()).contains("event-1");
            assertThat(projection.localization().operationName()).contains("workflow.advance");
        });
        assertThat(result.report()).get().asString().contains("workflow.advance", "event-1");
    }

    @Test
    void unknownBundleIsExplicitAndCannotLookLikeAFinding() {
        InvestigationService service = serviceWith(
            ignored -> InvestigationEvidenceSource.Replay.notFound(List.of("recovery warning")),
            result(EvaluationStatus.VIOLATED, EvaluationReasonCode.PREDICATE_VIOLATED, List.of("event-1"))
        );

        InvestigationResult result = service.investigate(request());

        assertThat(result.outcome()).isEqualTo(InvestigationResult.Outcome.NOT_FOUND);
        assertThat(result.isFinding()).isFalse();
        assertThat(result.recoveryWarnings()).containsExactly("recovery warning");
        assertThat(result.report()).isEmpty();
    }

    @Test
    void incompleteEvidenceAndContradictionArePreserved() {
        EvidenceBundle incomplete = new EvidenceBundle(
            "1", "bundle-1", NOW, List.of(event()),
            EvidenceCompleteness.builder().stateSnapshotComplete(false).missingSources(Set.of("state-writer")).build()
        );
        InvestigationService service = serviceWith(
            ignored -> InvestigationEvidenceSource.Replay.found(incomplete, List.of()),
            result(EvaluationStatus.INCONCLUSIVE, EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE, List.of())
        );

        InvestigationResult result = service.investigate(request());

        assertThat(result.projection()).get().extracting(DiagnosticProjector.Projection::status)
            .isEqualTo(DiagnosticProjector.Status.INCONCLUSIVE);
        assertThat(result.completeness()).get().extracting(EvidenceCompleteness::isFullyComplete).isEqualTo(false);

        InvestigationService contradictory = serviceWith(
            ignored -> InvestigationEvidenceSource.Replay.found(bundle(), List.of()),
            result(EvaluationStatus.CONTRADICTORY, EvaluationReasonCode.CONTRADICTORY_STATE_HISTORY, List.of("event-1"))
        );
        assertThat(contradictory.investigate(request()).projection()).get()
            .extracting(DiagnosticProjector.Projection::status)
            .isEqualTo(DiagnosticProjector.Status.CONTRADICTORY);
    }

    @Test
    void replayFailureIsExplicitAndDoesNotClaimPersistenceOrFinding() {
        InvestigationService service = serviceWith(
            ignored -> { throw new IOException("storage unavailable"); },
            result(EvaluationStatus.VIOLATED, EvaluationReasonCode.PREDICATE_VIOLATED, List.of("event-1"))
        );

        InvestigationResult result = service.investigate(request());

        assertThat(result.outcome()).isEqualTo(InvestigationResult.Outcome.FAILED);
        assertThat(result.failure()).contains("storage unavailable");
        assertThat(result.isFinding()).isFalse();
    }

    @Test
    void recoveryWarningsAreReturnedAndStoreSourceIsNotClosed() {
        AtomicInteger calls = new AtomicInteger();
        InvestigationEvidenceSource source = ignored -> {
            calls.incrementAndGet();
            return InvestigationEvidenceSource.Replay.found(bundle(), List.of("truncated tail"));
        };
        InvestigationService service = serviceWith(source,
            result(EvaluationStatus.SATISFIED, EvaluationReasonCode.PREDICATE_SATISFIED, List.of()));

        InvestigationResult first = service.investigate(request());
        service.investigate(request());

        assertThat(calls).hasValue(2);
        assertThat(first.recoveryWarnings()).containsExactly("truncated tail");
    }

    @Test
    void outputIsDeterministicForIdenticalReplay() {
        InvestigationService service = serviceWith(
            ignored -> InvestigationEvidenceSource.Replay.found(bundle(), List.of()),
            result(EvaluationStatus.VIOLATED, EvaluationReasonCode.PREDICATE_VIOLATED, List.of("event-1"))
        );

        String first = service.investigate(request()).report().orElseThrow();
        String second = service.investigate(request()).report().orElseThrow();

        assertThat(second).isEqualTo(first);
    }

    @Test
    void requestRequiresKnownBundleIdAndEnvironment() {
        assertThatThrownBy(() -> InvestigationRequest.byBundleId(" ", EnvironmentScope.TEST))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> InvestigationRequest.byBundleId("bundle-1", null))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    void projectionAndReportUseTheSameReplayedBundle() {
        EvidenceBundle replayed = bundle();
        InvestigationService service = serviceWith(
            ignored -> InvestigationEvidenceSource.Replay.found(replayed, List.of()),
            result(EvaluationStatus.VIOLATED, EvaluationReasonCode.PREDICATE_VIOLATED, List.of("event-1"))
        );

        InvestigationResult result = service.investigate(request());

        assertThat(result.completeness()).get().isEqualTo(replayed.completeness());
        assertThat(result.projection()).get().satisfies(projection ->
            assertThat(projection.supportingEventIds()).containsExactly("event-1"));
        assertThat(result.report()).get().asString().contains("event-1", "workflow.advance");
    }

    private static InvestigationService serviceWith(
        InvestigationEvidenceSource source,
        InvariantEvaluationResult evaluationResult
    ) {
        DefaultInvariantRegistry registry = new DefaultInvariantRegistry();
        registry.register(new FixedResultInvariant(evaluationResult));
        InvariantEngine engine = new InvariantEngine(
            EvaluationEngineConfig.defaults(), new FixedEvidenceClock(NOW), new UuidIdGenerator()
        );
        return new InvestigationService(source, registry, engine);
    }

    private static InvestigationRequest request() {
        return InvestigationRequest.byBundleId("bundle-1", EnvironmentScope.PRODUCTION_SAFE);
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

    private static InvariantEvaluationResult result(
        EvaluationStatus status,
        EvaluationReasonCode reason,
        List<String> supportingEvents
    ) {
        return new InvariantEvaluationResult(
            "evaluation-1", "order.state", "1", NOW,
            ScopeIdentity.bundleScope(EvaluationBoundary.BUNDLE_WINDOW),
            EvaluationBoundary.BUNDLE_WINDOW, status, reason,
            "Order state evaluation", supportingEvents, List.of(), Set.of(), 0L
        );
    }

    private record FixedResultInvariant(InvariantEvaluationResult result) implements Invariant {
        @Override public String id() { return result.invariantId(); }
        @Override public String version() { return result.invariantVersion(); }
        @Override public String description() { return "Fixed test invariant"; }
        @Override public InvariantMetadata metadata() {
            return new InvariantMetadata("test", Severity.INFO,
                Set.of(EnvironmentScope.TEST, EnvironmentScope.STAGING, EnvironmentScope.PRODUCTION_SAFE),
                ConsistencyModel.IMMEDIATE, Optional.empty());
        }
        @Override public EvidenceRequirements requirements() { return EvidenceRequirements.builder().build(); }
        @Override public List<InvariantEvaluationResult> evaluate(InvariantEvaluationContext context) {
            return List.of(result);
        }
    }
}
