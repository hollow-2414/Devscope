package io.devscope.api.invariant;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Validated metadata describing ownership, severity, environment permissions, and consistency
 * semantics of an invariant.
 */
public record InvariantMetadata(
    String owner,
    Severity severity,
    Set<EnvironmentScope> allowedEnvironments,
    ConsistencyModel consistencyModel,
    Optional<GraceWindowPolicy> graceWindowPolicy
) {
    public InvariantMetadata {
        if (owner == null || owner.isBlank()) {
            throw new IllegalArgumentException("owner must not be blank");
        }
        Objects.requireNonNull(severity, "severity must not be null");
        Objects.requireNonNull(allowedEnvironments, "allowedEnvironments must not be null");
        if (allowedEnvironments.isEmpty()) {
            throw new IllegalArgumentException("allowedEnvironments must not be empty");
        }
        allowedEnvironments = Set.copyOf(allowedEnvironments);
        Objects.requireNonNull(consistencyModel, "consistencyModel must not be null");
        graceWindowPolicy = graceWindowPolicy == null ? Optional.empty() : graceWindowPolicy;
        if (consistencyModel == ConsistencyModel.EVENTUALLY_CONSISTENT && graceWindowPolicy.isEmpty()) {
            throw new IllegalArgumentException(
                "EVENTUALLY_CONSISTENT invariants must declare a GraceWindowPolicy"
            );
        }
    }
}
