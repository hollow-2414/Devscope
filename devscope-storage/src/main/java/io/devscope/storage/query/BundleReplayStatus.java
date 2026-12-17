package io.devscope.storage.query;

/** Outcome of a bounded replay attempt. */
public enum BundleReplayStatus {
    REPLAYED,
    NOT_FOUND,
    UNAVAILABLE,
    INVALID,
    LIMIT_EXCEEDED,
    UNCLASSIFIED_FAILURE,
    NOT_ATTEMPTED
}
