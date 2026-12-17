package io.devscope.api.invariant;

/**
 * Primary evaluation outcome for an invariant evaluation.
 */
public enum EvaluationStatus {
    SATISFIED,
    VIOLATED,
    INCONCLUSIVE,
    CONTRADICTORY,
    NOT_EVALUATED
}
