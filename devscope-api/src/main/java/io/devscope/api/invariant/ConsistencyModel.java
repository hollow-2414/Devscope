package io.devscope.api.invariant;

/**
 * Consistency model declared by an invariant.
 */
public enum ConsistencyModel {
    IMMEDIATE,
    TRANSACTION_BOUNDARY,
    EVENTUALLY_CONSISTENT,
    RECONCILIATION_ONLY
}
