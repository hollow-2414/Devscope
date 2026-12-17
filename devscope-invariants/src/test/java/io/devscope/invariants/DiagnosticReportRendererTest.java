package io.devscope.invariants;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.evidence.RelationshipType;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvaluationReasonCode;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.InvariantEvaluationResult;
import io.devscope.api.invariant.ScopeIdentity;
import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceProvenance;
import io.devscope.evidence.model.EvidenceRelationship;
import io.devscope.evidence.model.ExecutionContext;
import io.devscope.evidence.model.OperationInfo;
import io.devscope.evidence.model.ServiceIdentity;
import io.devscope.evidence.model.TimestampInfo;
import io.devscope.invariants.diagnostics.DiagnosticProjector;
import io.devscope.invariants.diagnostics.DiagnosticReportRenderer;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class DiagnosticReportRendererTest {

    private static final Instant NOW = Instant.parse("2026-12-10T10:00:00Z");

    @Test
    void rendersLocalizedViolationWithResolvedSafeEventDetailsDeterministically() {
        EvidenceEvent event = event("evt-bad", "workflow.advance", Outcome.SUCCESS)
            .execution(ExecutionContext.builder().entityType("order").entityId("order-7")
                .correlationId("corr-7").build())
            .attribute("previousState", AttributeValue.ofEnum("CREATED"))
            .attribute("newState", AttributeValue.ofEnum("SHIPPED"))
            .attribute("secret.payload", AttributeValue.ofString("must-not-render"))
            .build();
        InvariantEvaluationResult result = result(
            EvaluationStatus.VIOLATED,
            EvaluationReasonCode.PREDICATE_VIOLATED,
            "Transition CREATED -> SHIPPED is not permitted",
            List.of("evt-bad"), List.of(), Set.of()
        );
        EvidenceBundle bundle = bundle(List.of(event), EvidenceCompleteness.builder().build());
        DiagnosticProjector.Projection projection = new DiagnosticProjector().project(bundle, List.of(result));

        DiagnosticReportRenderer renderer = new DiagnosticReportRenderer();
        String first = renderer.render(projection, bundle);
        String second = renderer.render(projection, bundle);

        assertThat(first).isEqualTo(second);
        assertThat(first).contains(
            "Finding status: LOCALIZED",
            "workflow.rule v1",
            "verdict=VIOLATED",
            "- entity: order/order-7",
            "- operation: workflow.advance",
            "previousState=CREATED",
            "newState=SHIPPED",
            "Root cause is undetermined"
        );
        assertThat(first).doesNotContain("must-not-render", "secret.payload");
    }

    @Test
    void rendersIncompleteEvidenceAndBoundsMissingReferences() {
        InvariantEvaluationResult result = result(
            EvaluationStatus.INCONCLUSIVE,
            EvaluationReasonCode.MISSING_REQUIRED_EVIDENCE,
            "Required state history is incomplete",
            List.of("missing-1", "missing-2", "missing-3"), List.of(), Set.of("state.history")
        );
        EvidenceCompleteness completeness = EvidenceCompleteness.builder()
            .droppedEventCount(2)
            .missingSources(Set.of("state-source"))
            .stateSnapshotComplete(false)
            .build();
        EvidenceBundle bundle = bundle(List.of(), completeness);
        DiagnosticProjector.Projection projection = new DiagnosticProjector().project(bundle, List.of(result));

        String report = new DiagnosticReportRenderer(2).render(projection, bundle);

        assertThat(report).contains(
            "Finding status: INCONCLUSIVE",
            "missing-1 | not present in supplied evidence bundle",
            "missing-2 | not present in supplied evidence bundle",
            "additional event reference(s) omitted",
            "fully complete: false",
            "missing evidence: evidence.loss, state-source, state.history",
            "Root cause is undetermined"
        );
        assertThat(report).doesNotContain("Supported mechanisms:\n- ASYNC_TASK_FAILURE_OBSERVED");
    }

    @Test
    void keepsCorrelationAndContradictionSemanticsVisible() {
        EvidenceEvent left = event("a", "workflow.advance", Outcome.SUCCESS)
            .execution(ExecutionContext.builder().correlationId("same").build())
            .relationship(EvidenceRelationship.of("b", RelationshipType.CAUSED_BY))
            .build();
        EvidenceEvent right = event("b", "workflow.advance", Outcome.SUCCESS)
            .execution(ExecutionContext.builder().correlationId("same").build())
            .relationship(EvidenceRelationship.of("a", RelationshipType.CAUSED_BY))
            .build();
        InvariantEvaluationResult result = result(
            EvaluationStatus.VIOLATED,
            EvaluationReasonCode.PREDICATE_VIOLATED,
            "State rule violated",
            List.of("a"), List.of("b"), Set.of()
        );
        EvidenceBundle bundle = bundle(List.of(left, right), EvidenceCompleteness.builder().build());
        DiagnosticProjector.Projection projection = new DiagnosticProjector().project(bundle, List.of(result));

        String report = new DiagnosticReportRenderer().render(projection, bundle);

        assertThat(projection.status()).isEqualTo(DiagnosticProjector.Status.CONTRADICTORY);
        assertThat(projection.supportedMechanisms()).isEmpty();
        assertThat(report).contains(
            "Finding status: CONTRADICTORY",
            "Contradicting evidence:",
            "Contradictory evidence is retained; no competing explanation was selected as established.",
            "Root cause is undetermined"
        );
    }

    @Test
    void rendersSatisfiedEvaluationWithoutInventingFinding() {
        EvidenceEvent event = event("evt-ok", "workflow.advance", Outcome.SUCCESS).build();
        InvariantEvaluationResult result = result(
            EvaluationStatus.SATISFIED,
            EvaluationReasonCode.PREDICATE_SATISFIED,
            "Transition is permitted",
            List.of("evt-ok"), List.of(), Set.of()
        );
        EvidenceBundle bundle = bundle(List.of(event), EvidenceCompleteness.builder().build());
        DiagnosticProjector.Projection projection = new DiagnosticProjector().project(bundle, List.of(result));

        String report = new DiagnosticReportRenderer().render(projection, bundle);

        assertThat(report).contains("Finding status: OBSERVED_ONLY", "verdict=SATISFIED");
        assertThat(report).doesNotContain("verdict=VIOLATED");
    }

    private static InvariantEvaluationResult result(
        EvaluationStatus status,
        EvaluationReasonCode reason,
        String explanation,
        List<String> supporting,
        List<String> contradicting,
        Set<String> missing
    ) {
        return new InvariantEvaluationResult(
            "eval-1", "workflow.rule", "1", NOW,
            ScopeIdentity.bundleScope(EvaluationBoundary.BUNDLE_WINDOW),
            EvaluationBoundary.BUNDLE_WINDOW, status, reason, explanation,
            supporting, contradicting, missing, 0L
        );
    }

    private static EvidenceBundle bundle(List<EvidenceEvent> events, EvidenceCompleteness completeness) {
        return new EvidenceBundle("1", "bundle-1", NOW, events, completeness);
    }

    private static EvidenceEvent.Builder event(String id, String operation, Outcome outcome) {
        return EvidenceEvent.builder()
            .eventId(id)
            .eventType(EventType.DOMAIN_STATE_CHANGE)
            .timing(new TimestampInfo(NOW, ClockSource.SYSTEM, Optional.empty(), Optional.of(1L), Optional.of(1L)))
            .service(new ServiceIdentity("svc", Optional.empty(), Optional.of("inst"), Optional.empty()))
            .execution(ExecutionContext.empty())
            .operation(new OperationInfo(operation, OperationKind.INTERNAL, outcome))
            .provenance(EvidenceProvenance.direct(io.devscope.api.evidence.EvidenceOrigin.EXPLICIT_API, "test", "1"));
    }
}
