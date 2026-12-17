package io.devscope.api.capture;

import java.util.Objects;
import java.util.Optional;

/** Immutable result of asynchronous bundle admission. */
public record BundleAdmissionReceipt(Status status, Optional<String> bundleId) {
    public enum Status { ACCEPTED, REJECTED, FAILED, DROPPED }

    public BundleAdmissionReceipt {
        Objects.requireNonNull(status, "status must not be null");
        bundleId = Objects.requireNonNull(bundleId, "bundleId must not be null");
        if (status == Status.ACCEPTED && bundleId.isEmpty()) {
            throw new IllegalArgumentException("accepted admission requires a bundle ID");
        }
        if (status != Status.ACCEPTED && bundleId.isPresent()) {
            throw new IllegalArgumentException("rejected admission must not expose a bundle ID");
        }
    }

    public static BundleAdmissionReceipt accepted(String bundleId) {
        return new BundleAdmissionReceipt(Status.ACCEPTED, Optional.of(bundleId));
    }

    public static BundleAdmissionReceipt rejected() {
        return new BundleAdmissionReceipt(Status.REJECTED, Optional.empty());
    }

    public static BundleAdmissionReceipt failed() {
        return new BundleAdmissionReceipt(Status.FAILED, Optional.empty());
    }

    public static BundleAdmissionReceipt dropped() {
        return new BundleAdmissionReceipt(Status.DROPPED, Optional.empty());
    }
}
