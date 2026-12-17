package io.devscope.invariants.engine;

import java.time.Duration;
import java.util.Objects;

/**
 * Configuration for {@link InvariantEngine}.
 */
public record EvaluationEngineConfig(
    boolean failOnEvaluatorError,
    Duration slowEvaluationWarningThreshold
) {
    public EvaluationEngineConfig {
        Objects.requireNonNull(slowEvaluationWarningThreshold, "slowEvaluationWarningThreshold must not be null");
        if (slowEvaluationWarningThreshold.isNegative()) {
            throw new IllegalArgumentException("slowEvaluationWarningThreshold must be >= 0");
        }
    }

    public static EvaluationEngineConfig defaults() {
        return new EvaluationEngineConfig(false, Duration.ofMillis(50));
    }

    public static EvaluationEngineConfig strictTestMode() {
        return new EvaluationEngineConfig(true, Duration.ofMillis(50));
    }
}
