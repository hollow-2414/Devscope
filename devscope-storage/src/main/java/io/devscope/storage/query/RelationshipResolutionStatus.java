package io.devscope.storage.query;

public enum RelationshipResolutionStatus {
    RESOLVED_WITHIN_SCOPE,
    AMBIGUOUS_TARGET,
    TARGET_NOT_REPLAYED,
    TARGET_ABSENT_FROM_RETURNED_EVIDENCE,
    EXTERNAL_OR_UNAVAILABLE,
    UNKNOWN_SCOPE,
    RESOLUTION_NOT_PROCESSED,
    // Compatibility names retained for callers of the initial prototype.
    RESOLVED_WITHIN_ASSEMBLY,
    UNRESOLVED_EXTERNAL_OR_ABSENT
}
