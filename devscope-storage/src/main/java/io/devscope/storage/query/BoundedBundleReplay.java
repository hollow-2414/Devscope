package io.devscope.storage.query;

import io.devscope.evidence.model.EvidenceBundle;

import java.util.Objects;
import java.util.Optional;

/** Result of one bounded replay; a partial bundle is never exposed. */
public record BoundedBundleReplay(
    BundleReplayStatus status,
    Optional<EvidenceBundle> bundle,
    Optional<ReplayFailure> failure,
    int eventCount,
    long decodedPayloadBytes
) {
    public BoundedBundleReplay {
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(bundle, "bundle must not be null");
        Objects.requireNonNull(failure, "failure must not be null");
        if (eventCount < 0 || decodedPayloadBytes < 0) {
            throw new IllegalArgumentException("replay counters must not be negative");
        }
        if (status == BundleReplayStatus.REPLAYED && (bundle.isEmpty() || failure.isPresent())) {
            throw new IllegalArgumentException("REPLAYED requires a bundle and no failure");
        }
        if (status != BundleReplayStatus.REPLAYED && bundle.isPresent()) {
            throw new IllegalArgumentException("non-REPLAYED result must not expose a bundle");
        }
    }

    public static BoundedBundleReplay notFound() {
        return new BoundedBundleReplay(BundleReplayStatus.NOT_FOUND, Optional.empty(), Optional.empty(), 0, 0);
    }

    public static BoundedBundleReplay failed(BundleReplayStatus status, ReplayFailure failure, int events, long bytes) {
        if (status == BundleReplayStatus.REPLAYED || status == BundleReplayStatus.NOT_FOUND) {
            throw new IllegalArgumentException("status must describe a failure");
        }
        return new BoundedBundleReplay(status, Optional.empty(), Optional.of(failure), events, bytes);
    }

    public static BoundedBundleReplay replayed(EvidenceBundle bundle, int events, long bytes) {
        return new BoundedBundleReplay(BundleReplayStatus.REPLAYED, Optional.of(bundle), Optional.empty(), events, bytes);
    }
}
