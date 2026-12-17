package io.devscope.invariants;

import io.devscope.api.evidence.ClockSource;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.evidence.RelationshipType;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvaluationReasonCode;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.InvariantEvaluationResult;
import io.devscope.api.invariant.ScopeIdentity;
import io.devscope.core.time.FixedEvidenceClock;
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
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class DiagnosticProjectorTest {

    @Test
    void explicitAsyncFailureProducesDeterministicSupportedMechanism() {
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        EvidenceEvent submit = event("submit", "async.submit", Outcome.UNKNOWN)
            .attribute("async.phase", AttributeValue.ofEnum("SUBMIT"))
            .attribute("async.handoff.id", AttributeValue.ofString("h1"))
            .build();
        EvidenceEvent complete = event("complete", "async.complete", Outcome.FAILURE)
            .attribute("async.phase", AttributeValue.ofEnum("COMPLETE"))
            .attribute("async.handoff.id", AttributeValue.ofString("h1"))
            .relationship(new EvidenceRelationship(
                "submit", RelationshipType.ASYNC_FOLLOWS_FROM,
                Optional.empty(), Optional.of("h1")
            ))
            .build();

        DiagnosticProjector.Projection projection = new DiagnosticProjector().project(
            new EvidenceBundle("1", "bundle-1", now, List.of(complete, submit), EvidenceCompleteness.builder().build()),
            List.of()
        );

        assertThat(projection.status()).isEqualTo(DiagnosticProjector.Status.MECHANISM_SUPPORTED);
        assertThat(projection.supportedMechanisms())
            .extracting(DiagnosticProjector.Mechanism::mechanismId)
            .containsExactly("ASYNC_TASK_FAILURE_OBSERVED");
        assertThat(projection.supportedMechanisms().get(0).supportingEventIds())
            .containsExactly("complete", "submit");
    }

    @Test
    void sharedCorrelationWithoutCausalLinkCannotSupportMechanism() {
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        EvidenceEvent event = event("state", "workflow.advance", Outcome.SUCCESS)
            .execution(ExecutionContext.builder().correlationId("corr-1").build())
            .build();
        InvariantEvaluationResult violation = new InvariantEvaluationResult(
            "eval-1", "workflow.rule", "1", now,
            ScopeIdentity.bundleScope(EvaluationBoundary.BUNDLE_WINDOW),
            EvaluationBoundary.BUNDLE_WINDOW,
            EvaluationStatus.VIOLATED,
            EvaluationReasonCode.PREDICATE_VIOLATED,
            "State rule violated",
            List.of("state"), List.of(), java.util.Set.of(), 0L
        );

        DiagnosticProjector.Projection projection = new DiagnosticProjector().project(
            new EvidenceBundle("1", "bundle-2", now, List.of(event), EvidenceCompleteness.builder().build()),
            List.of(violation)
        );

        assertThat(projection.status()).isEqualTo(DiagnosticProjector.Status.LOCALIZED);
        assertThat(projection.supportedMechanisms()).isEmpty();
        assertThat(projection.localization().eventId()).contains("state");
    }

    private static EvidenceEvent.Builder event(String id, String operation, Outcome outcome) {
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        return EvidenceEvent.builder()
            .eventId(id)
            .eventType(EventType.SERVICE_OPERATION)
            .timing(new TimestampInfo(now, ClockSource.SYSTEM, Optional.empty(), Optional.of(1L), Optional.of(1L)))
            .service(new ServiceIdentity("svc", Optional.empty(), Optional.of("inst"), Optional.empty()))
            .execution(ExecutionContext.empty())
            .operation(new OperationInfo(operation, OperationKind.INTERNAL, outcome))
            .provenance(EvidenceProvenance.direct(EvidenceOrigin.STARTER_HOOK, "test", "1"));
    }
}
