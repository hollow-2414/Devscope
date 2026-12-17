package io.devscope.api.invariant;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Immutable, deterministic result of evaluating an invariant against an evidence context.
 * {@link #evaluationDurationNanos()} is execution telemetry and does not affect decision semantics.
 */
public record InvariantEvaluationResult(
    String evaluationId,
    String invariantId,
    String invariantVersion,
    Instant evaluatedAt,
    ScopeIdentity scope,
    EvaluationBoundary boundary,
    EvaluationStatus status,
    EvaluationReasonCode reasonCode,
    String explanation,
    List<String> supportingEventIds,
    List<String> contradictingEventIds,
    Set<String> missingEvidence,
    long evaluationDurationNanos
) {
    public InvariantEvaluationResult {
        if (evaluationId == null || evaluationId.isBlank()) {
            throw new IllegalArgumentException("evaluationId must not be blank");
        }
        if (invariantId == null || invariantId.isBlank()) {
            throw new IllegalArgumentException("invariantId must not be blank");
        }
        if (invariantVersion == null || invariantVersion.isBlank()) {
            throw new IllegalArgumentException("invariantVersion must not be blank");
        }
        Objects.requireNonNull(evaluatedAt, "evaluatedAt must not be null");
        Objects.requireNonNull(scope, "scope must not be null");
        Objects.requireNonNull(boundary, "boundary must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(reasonCode, "reasonCode must not be null");
        if (explanation == null || explanation.isBlank()) {
            throw new IllegalArgumentException("explanation must not be blank");
        }
        supportingEventIds = supportingEventIds == null ? List.of() : List.copyOf(supportingEventIds);
        contradictingEventIds = contradictingEventIds == null ? List.of() : List.copyOf(contradictingEventIds);
        missingEvidence = missingEvidence == null ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(missingEvidence));
        if (evaluationDurationNanos < 0L) {
            throw new IllegalArgumentException("evaluationDurationNanos must be >= 0");
        }
    }

    public InvariantEvaluationResult withDurationNanos(long durationNanos) {
        return new InvariantEvaluationResult(
            evaluationId,
            invariantId,
            invariantVersion,
            evaluatedAt,
            scope,
            boundary,
            status,
            reasonCode,
            explanation,
            supportingEventIds,
            contradictingEventIds,
            missingEvidence,
            durationNanos
        );
    }
}
