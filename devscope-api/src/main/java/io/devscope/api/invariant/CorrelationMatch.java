package io.devscope.api.invariant;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Explicit correlation candidate surfaced by {@link CorrelationView}.
 */
public record CorrelationMatch(
    CorrelationMatchBasis basis,
    String sourceEventId,
    String targetEventId,
    Optional<String> correlationKey,
    List<String> matchedEventIds
) {
    public CorrelationMatch {
        Objects.requireNonNull(basis, "basis must not be null");
        if (sourceEventId == null || sourceEventId.isBlank()) {
            throw new IllegalArgumentException("sourceEventId must not be blank");
        }
        if (targetEventId == null || targetEventId.isBlank()) {
            throw new IllegalArgumentException("targetEventId must not be blank");
        }
        correlationKey = correlationKey == null ? Optional.empty() : correlationKey;
        matchedEventIds = matchedEventIds == null ? List.of() : List.copyOf(matchedEventIds);
    }
}
