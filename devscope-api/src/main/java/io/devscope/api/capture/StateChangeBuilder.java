package io.devscope.api.capture;

import java.util.concurrent.CompletionStage;

/**
 * Fluent builder for recording an explicit domain state-change event.
 * Implementations must validate/redact/tokenize inputs before queueing and fail open by default.
 */
public interface StateChangeBuilder {

    StateChangeBuilder entityType(String entityType);

    StateChangeBuilder entityId(String entityId);

    StateChangeBuilder previousState(String previousState);

    StateChangeBuilder newState(String newState);

    StateChangeBuilder operation(String operationName);

    StateChangeBuilder exceptionFlag(String flag);

    StateChangeBuilder attribute(String key, String value);

    StateChangeBuilder attribute(String key, long value);

    StateChangeBuilder attribute(String key, boolean value);

    void record();

    /** Records the event and completes when its containing bundle is admitted or rejected. */
    default CompletionStage<BundleAdmissionReceipt> recordWithReceipt() {
        record();
        return java.util.concurrent.CompletableFuture.completedFuture(BundleAdmissionReceipt.failed());
    }
}
