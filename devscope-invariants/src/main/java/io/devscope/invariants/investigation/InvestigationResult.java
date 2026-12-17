package io.devscope.invariants.investigation;

import io.devscope.evidence.completeness.EvidenceCompleteness;
import io.devscope.invariants.diagnostics.DiagnosticProjector;
import io.devscope.invariants.engine.EngineEvaluationSummary;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Immutable outcome of one read-only investigation. */
public record InvestigationResult(
    Outcome outcome,
    Optional<EngineEvaluationSummary> evaluation,
    Optional<DiagnosticProjector.Projection> projection,
    Optional<String> report,
    Optional<EvidenceCompleteness> completeness,
    List<String> recoveryWarnings,
    Optional<String> failure
) {
    public enum Outcome { FOUND, NOT_FOUND, FAILED }

    public InvestigationResult {
        Objects.requireNonNull(outcome, "outcome must not be null");
        evaluation = evaluation == null ? Optional.empty() : evaluation;
        projection = projection == null ? Optional.empty() : projection;
        report = report == null ? Optional.empty() : report;
        completeness = completeness == null ? Optional.empty() : completeness;
        recoveryWarnings = recoveryWarnings == null ? List.of() : List.copyOf(recoveryWarnings);
        failure = failure == null ? Optional.empty() : failure;
        if (outcome == Outcome.FOUND && (evaluation.isEmpty() || projection.isEmpty()
            || report.isEmpty() || completeness.isEmpty() || failure.isPresent())) {
            throw new IllegalArgumentException("FOUND result must contain evaluation, projection, report and completeness");
        }
        if (outcome == Outcome.NOT_FOUND && (evaluation.isPresent() || projection.isPresent()
            || report.isPresent() || completeness.isPresent() || failure.isPresent())) {
            throw new IllegalArgumentException("NOT_FOUND result must not contain a finding");
        }
        if (outcome == Outcome.FAILED && failure.isEmpty()) {
            throw new IllegalArgumentException("FAILED result must contain a failure description");
        }
    }

    public boolean isFinding() {
        return outcome == Outcome.FOUND && projection.map(p -> p.status() != DiagnosticProjector.Status.INCONCLUSIVE).orElse(false);
    }
}
