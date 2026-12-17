package io.devscope.api.invariant;

import java.util.Objects;
import java.util.Optional;

/**
 * Identifies the target scope for an evaluation result.
 */
public record ScopeIdentity(
    Optional<String> entityType,
    Optional<String> entityId,
    Optional<String> traceId,
    Optional<String> transactionId,
    EvaluationBoundary boundary
) {
    public ScopeIdentity {
        entityType = entityType == null ? Optional.empty() : entityType;
        entityId = entityId == null ? Optional.empty() : entityId;
        traceId = traceId == null ? Optional.empty() : traceId;
        transactionId = transactionId == null ? Optional.empty() : transactionId;
        Objects.requireNonNull(boundary, "boundary must not be null");
    }

    public static ScopeIdentity bundleScope(EvaluationBoundary boundary) {
        return new ScopeIdentity(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), boundary);
    }
}
