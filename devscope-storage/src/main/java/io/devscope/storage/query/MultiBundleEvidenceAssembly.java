package io.devscope.storage.query;

import java.util.List;
import java.util.Objects;

/** Immutable bounded assembly; it never exposes a synthetic merged EvidenceBundle. */
public record MultiBundleEvidenceAssembly(
    List<String> requestedBundleIds,
    List<BundleAssemblyResult> bundleResults,
    AggregateRequestedSetStatus requestedSetStatus,
    AggregateEvidenceCompleteness aggregateCompleteness,
    WorkflowPopulationCompleteness workflowPopulationCompleteness,
    List<RelationshipResolution> relationshipResolutions,
    List<DuplicateEventIdDiagnostic> duplicateEventIds,
    int replayedEventCount,
    long replayedDecodedPayloadBytes,
    boolean relationshipResolutionComplete,
    int unprocessedRelationshipCount,
    int unreportedDuplicateEventIdCount
) {
    public MultiBundleEvidenceAssembly {
        requestedBundleIds = immutable(requestedBundleIds, "requestedBundleIds");
        bundleResults = immutable(bundleResults, "bundleResults");
        relationshipResolutions = immutable(relationshipResolutions, "relationshipResolutions");
        duplicateEventIds = immutable(duplicateEventIds, "duplicateEventIds");
        Objects.requireNonNull(requestedSetStatus, "requestedSetStatus must not be null");
        Objects.requireNonNull(aggregateCompleteness, "aggregateCompleteness must not be null");
        Objects.requireNonNull(workflowPopulationCompleteness, "workflowPopulationCompleteness must not be null");
        if (replayedEventCount < 0 || replayedDecodedPayloadBytes < 0
            || unprocessedRelationshipCount < 0 || unreportedDuplicateEventIdCount < 0) {
            throw new IllegalArgumentException("aggregate replay counters must not be negative");
        }
    }

    private static <T> List<T> immutable(List<T> values, String name) {
        Objects.requireNonNull(values, name + " must not be null");
        return List.copyOf(values);
    }
}
