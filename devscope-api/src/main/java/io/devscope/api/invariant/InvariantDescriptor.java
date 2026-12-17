package io.devscope.api.invariant;

import java.util.Objects;

/**
 * Immutable descriptor summarizing a registered invariant without exposing mutable state.
 */
public record InvariantDescriptor(
    String id,
    String version,
    String description,
    InvariantMetadata metadata,
    EvidenceRequirements requirements
) {
    public InvariantDescriptor {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("version must not be blank");
        }
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("description must not be blank");
        }
        Objects.requireNonNull(metadata, "metadata must not be null");
        Objects.requireNonNull(requirements, "requirements must not be null");
    }
}
