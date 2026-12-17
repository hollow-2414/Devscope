package io.devscope.storage.query;

/** Aggregate status of the explicitly requested bundle set. */
public enum AggregateRequestedSetStatus {
    REQUESTED_SET_REPLAYED,
    PARTIAL_REQUESTED_SET,
    NO_REQUESTED_BUNDLES_AVAILABLE,
    REJECTED_BY_LIMIT,
    STORAGE_UNAVAILABLE
}
