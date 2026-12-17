package io.devscope.api.invariant;

/**
 * Execution environment categories in which an invariant is permitted to run.
 */
public enum EnvironmentScope {
    TEST,
    STAGING,
    PRODUCTION_SAFE
}
