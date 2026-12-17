package io.devscope.invariants.engine;

import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.InvariantEvaluationResult;

import java.util.List;
import java.util.Objects;

/**
 * Deterministic evaluation summary preserving all per-occurrence/per-scope results alongside
 * an aggregated {@link EvaluationStatus}.
 */
public record EngineEvaluationSummary(
    EvaluationStatus aggregateStatus,
    List<InvariantEvaluationResult> results,
    List<String> slowInvariantWarnings
) {
    public EngineEvaluationSummary {
        Objects.requireNonNull(aggregateStatus, "aggregateStatus must not be null");
        results = results == null ? List.of() : List.copyOf(results);
        slowInvariantWarnings = slowInvariantWarnings == null ? List.of() : List.copyOf(slowInvariantWarnings);
    }

    public static EvaluationStatus aggregateStatus(List<InvariantEvaluationResult> results) {
        if (results.isEmpty()) {
            return EvaluationStatus.NOT_EVALUATED;
        }
        EvaluationStatus best = EvaluationStatus.NOT_EVALUATED;
        for (InvariantEvaluationResult result : results) {
            if (precedence(result.status()) < precedence(best)) {
                best = result.status();
            }
        }
        return best;
    }

    private static int precedence(EvaluationStatus status) {
        return switch (status) {
            case CONTRADICTORY -> 0;
            case VIOLATED -> 1;
            case INCONCLUSIVE -> 2;
            case SATISFIED -> 3;
            case NOT_EVALUATED -> 4;
        };
    }
}
