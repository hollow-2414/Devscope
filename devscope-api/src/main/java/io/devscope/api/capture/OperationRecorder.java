package io.devscope.api.capture;

import java.util.concurrent.CompletionStage;

import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;

/**
 * Fluent builder for recording an explicit operation event.
 */
public interface OperationRecorder {

    OperationRecorder kind(OperationKind kind);

    OperationRecorder outcome(Outcome outcome);

    OperationRecorder entityType(String entityType);

    OperationRecorder entityId(String entityId);

    OperationRecorder attribute(String key, String value);

    OperationRecorder attribute(String key, long value);

    OperationRecorder attribute(String key, boolean value);

    void record();

    /** Records the event and completes when its containing bundle is admitted or rejected. */
    default CompletionStage<BundleAdmissionReceipt> recordWithReceipt() {
        record();
        return java.util.concurrent.CompletableFuture.completedFuture(BundleAdmissionReceipt.failed());
    }
}
