package io.devscope.storage.query;

import java.util.List;
import java.util.Objects;

/** Ambiguous repeated event identity preserved across assembled bundles. */
public record DuplicateEventIdDiagnostic(String eventId, List<String> bundleIds, int occurrenceCount) {
    public DuplicateEventIdDiagnostic {
        Objects.requireNonNull(eventId, "eventId must not be null");
        bundleIds = bundleIds == null ? List.of() : List.copyOf(bundleIds);
        if (occurrenceCount < 2) {
            throw new IllegalArgumentException("occurrenceCount must be at least 2");
        }
    }
}
