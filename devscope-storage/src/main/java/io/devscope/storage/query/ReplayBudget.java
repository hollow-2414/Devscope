package io.devscope.storage.query;

/** Bounds for one bundle replay.  The byte bound counts record payload bytes read by the replay. */
public record ReplayBudget(int maxEvents, long maxDecodedPayloadBytes) {
    public ReplayBudget {
        if (maxEvents <= 0) {
            throw new IllegalArgumentException("maxEvents must be > 0");
        }
        if (maxDecodedPayloadBytes <= 0) {
            throw new IllegalArgumentException("maxDecodedPayloadBytes must be > 0");
        }
    }
}
