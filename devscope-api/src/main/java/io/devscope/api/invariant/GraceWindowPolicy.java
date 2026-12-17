package io.devscope.api.invariant;

import java.time.Duration;
import java.util.Objects;

/**
 * Explicit eventual-consistency grace window policy.
 */
public record GraceWindowPolicy(
    Duration duration,
    GraceWindowBasis basis
) {
    public GraceWindowPolicy {
        Objects.requireNonNull(duration, "duration must not be null");
        Objects.requireNonNull(basis, "basis must not be null");
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException("grace window duration must be > 0");
        }
    }
}
