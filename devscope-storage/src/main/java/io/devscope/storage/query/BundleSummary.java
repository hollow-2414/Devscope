package io.devscope.storage.query;

import io.devscope.evidence.completeness.EvidenceCompleteness;

import java.time.Instant;
import java.util.Objects;
import java.util.OptionalInt;

public record BundleSummary(
    String bundleId,
    Instant createdAt,
    String schemaVersion,
    EvidenceCompleteness persistedCompleteness,
    OptionalInt eventCount,
    BundleAvailability availability
) {
    public BundleSummary {
        Objects.requireNonNull(bundleId, "bundleId must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(schemaVersion, "schemaVersion must not be null");
        Objects.requireNonNull(persistedCompleteness, "persistedCompleteness must not be null");
        eventCount = eventCount == null ? OptionalInt.empty() : eventCount;
        Objects.requireNonNull(availability, "availability must not be null");
    }
}
