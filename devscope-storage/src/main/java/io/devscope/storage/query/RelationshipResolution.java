package io.devscope.storage.query;

import io.devscope.evidence.model.EvidenceRelationship;

import java.util.List;
import java.util.Objects;

/** Resolution of one explicitly recorded relationship without altering the original evidence. */
public record RelationshipResolution(
    String sourceBundleId,
    String sourceEventId,
    EvidenceRelationship relationship,
    RelationshipResolutionStatus status,
    List<String> matchingBundleIds
) {
    public RelationshipResolution {
        Objects.requireNonNull(sourceBundleId, "sourceBundleId must not be null");
        Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
        Objects.requireNonNull(relationship, "relationship must not be null");
        Objects.requireNonNull(status, "status must not be null");
        matchingBundleIds = matchingBundleIds == null ? List.of() : List.copyOf(matchingBundleIds);
    }
}
