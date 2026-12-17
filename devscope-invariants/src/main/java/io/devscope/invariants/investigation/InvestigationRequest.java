package io.devscope.invariants.investigation;

import io.devscope.api.invariant.EnvironmentScope;

import java.util.Objects;

/** Immutable request for investigating one persisted evidence bundle. */
public record InvestigationRequest(String bundleId, EnvironmentScope environment) {
    public InvestigationRequest {
        if (bundleId == null || bundleId.isBlank()) {
            throw new IllegalArgumentException("bundleId must not be blank");
        }
        Objects.requireNonNull(environment, "environment must not be null");
    }

    public static InvestigationRequest byBundleId(String bundleId, EnvironmentScope environment) {
        return new InvestigationRequest(bundleId, environment);
    }
}
