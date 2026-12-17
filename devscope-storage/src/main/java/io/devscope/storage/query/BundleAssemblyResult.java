package io.devscope.storage.query;

import java.util.Objects;

/** One requested bundle and its original bounded replay result. */
public record BundleAssemblyResult(String bundleId, BoundedBundleReplay replay) {
    public BundleAssemblyResult {
        Objects.requireNonNull(bundleId, "bundleId must not be null");
        Objects.requireNonNull(replay, "replay must not be null");
    }
}
