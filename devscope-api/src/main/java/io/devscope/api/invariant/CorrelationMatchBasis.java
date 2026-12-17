package io.devscope.api.invariant;

/**
 * Basis on which two evidence records are associated. Association alone never proves causal
 * ordering or identical business-operation identity.
 */
public enum CorrelationMatchBasis {
    EXPLICIT_CAUSAL_LINK,
    CORRELATED_RELATIONSHIP,
    TRANSACTION_AND_ENTITY,
    CORRELATION_AND_ENTITY,
    MESSAGE_ID
}
