package io.devscope.api.invariant;

/**
 * Timestamp basis used to measure an eventual-consistency grace window.
 */
public enum GraceWindowBasis {
    EVENT_TIME,
    TRANSACTION_COMMIT_TIME,
    OBSERVED_TIME
}
