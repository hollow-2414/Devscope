package io.devscope.spring.boot.autoconfigure.config;

/**
 * Runtime capture policy mode. Changes capture scope, never invariant correctness semantics.
 */
public enum CaptureMode {
    DISABLED,
    DEVELOPMENT,
    TEST,
    STAGING,
    PRODUCTION_SAFE
}
