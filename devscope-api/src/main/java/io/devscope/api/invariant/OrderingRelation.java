package io.devscope.api.invariant;

/**
 * Partial-order relationship between two evidence events.
 */
public enum OrderingRelation {
    KNOWN_CAUSAL_BEFORE,
    KNOWN_CAUSAL_AFTER,
    KNOWN_LOCAL_SEQUENCE_BEFORE,
    KNOWN_LOCAL_SEQUENCE_AFTER,
    PARTIAL_UNORDERED,
    AMBIGUOUS,
    CONTRADICTORY
}
