package io.devscope.api.invariant;

/**
 * Evaluation boundary at which an invariant predicate is enforced.
 */
public enum EvaluationBoundary {
    IMMEDIATE_EVENT,
    TRANSACTION_COMMIT,
    GRACE_WINDOW,
    BUNDLE_WINDOW
}
