package io.devscope.storage.query;

import io.devscope.storage.segment.SegmentRecovery;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record BundleCatalogPage(
    List<BundleSummary> bundles,
    Optional<String> nextCursor,
    boolean hasMore,
    CatalogCompleteness completeness,
    List<SegmentRecovery.RecoveryWarning> recoveryWarnings
) {
    public BundleCatalogPage {
        bundles = List.copyOf(Objects.requireNonNull(bundles, "bundles must not be null"));
        nextCursor = nextCursor == null ? Optional.empty() : nextCursor;
        Objects.requireNonNull(completeness, "completeness must not be null");
        recoveryWarnings = List.copyOf(Objects.requireNonNull(recoveryWarnings, "recoveryWarnings must not be null"));
    }
}
