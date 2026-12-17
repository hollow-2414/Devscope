package io.devscope.spring.boot.autoconfigure.capture;

/** Internal handoff from persisted workflow bundles to the automatic evaluator. */
public interface WorkflowEvaluationHandler {
    void onPersisted(String bundleId);
}
