package io.devscope.api.capture;

import java.util.Objects;
import java.util.Optional;

/**
 * Immutable lifecycle notification for an asynchronously created evidence bundle.
 * {@link Phase#ACCEPTED} means only that the bundle entered the storage queue;
 * {@link Phase#PERSISTED} is the only phase that makes the bundle available for replay.
 */
public record BundleLifecycleEvent(
    String bundleId,
    Phase phase,
    Optional<String> failureSummary
) {
    public enum Phase { ACCEPTED, PERSISTED, FAILED, DROPPED }

    public BundleLifecycleEvent {
        Objects.requireNonNull(bundleId, "bundleId must not be null");
        if (bundleId.isBlank()) {
            throw new IllegalArgumentException("bundleId must not be blank");
        }
        Objects.requireNonNull(phase, "phase must not be null");
        failureSummary = Objects.requireNonNull(failureSummary, "failureSummary must not be null");
        if (phase == Phase.FAILED && failureSummary.isEmpty()) {
            throw new IllegalArgumentException("failed lifecycle events require a failure summary");
        }
        if (phase != Phase.FAILED && failureSummary.isPresent()) {
            throw new IllegalArgumentException("only failed lifecycle events may contain a failure summary");
        }
    }

    public static BundleLifecycleEvent accepted(String bundleId) {
        return new BundleLifecycleEvent(bundleId, Phase.ACCEPTED, Optional.empty());
    }

    public static BundleLifecycleEvent persisted(String bundleId) {
        return new BundleLifecycleEvent(bundleId, Phase.PERSISTED, Optional.empty());
    }

    public static BundleLifecycleEvent failed(String bundleId, Throwable failure) {
        Objects.requireNonNull(failure, "failure must not be null");
        String summary = failure.getClass().getName()
            + (failure.getMessage() == null ? "" : ": " + failure.getMessage());
        return new BundleLifecycleEvent(bundleId, Phase.FAILED, Optional.of(summary));
    }

    public static BundleLifecycleEvent dropped(String bundleId) {
        return new BundleLifecycleEvent(bundleId, Phase.DROPPED, Optional.empty());
    }
}
