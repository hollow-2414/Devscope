package io.devscope.api.capture;

import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;

/**
 * Public application-facing capture entry point. Returns a zero-overhead no-op implementation
 * when DevScope is disabled.
 */
public interface DevScopeClient {

    boolean isEnabled();

    StateChangeBuilder stateChange();

    /** Opens a synchronous scope whose recorded state changes are submitted as one evaluation unit. */
    default WorkflowScope beginWorkflow(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("workflow name must not be blank");
        }
        return WorkflowScope.noOp();
    }

    OperationRecorder operation(String operationName);

    /**
     * Registers an application callback for bundle lifecycle notifications. Notifications are
     * asynchronous and best effort; a callback must not block or throw. Implementations must
     * never interpret {@link BundleLifecycleEvent.Phase#ACCEPTED} as persistence.
     */
    default void addBundleLifecycleListener(BundleLifecycleListener listener) {
        if (listener == null) {
            throw new NullPointerException("listener must not be null");
        }
    }

    /** Removes a previously registered lifecycle listener when supported. */
    default void removeBundleLifecycleListener(BundleLifecycleListener listener) {
        if (listener == null) {
            throw new NullPointerException("listener must not be null");
        }
    }

    static DevScopeClient noOp() {
        return NoOpDevScopeClient.INSTANCE;
    }

    final class NoOpDevScopeClient implements DevScopeClient {
        private static final NoOpDevScopeClient INSTANCE = new NoOpDevScopeClient();
        private static final StateChangeBuilder NO_OP_STATE_BUILDER = new StateChangeBuilder() {
            @Override public StateChangeBuilder entityType(String entityType) { return this; }
            @Override public StateChangeBuilder entityId(String entityId) { return this; }
            @Override public StateChangeBuilder previousState(String previousState) { return this; }
            @Override public StateChangeBuilder newState(String newState) { return this; }
            @Override public StateChangeBuilder operation(String operationName) { return this; }
            @Override public StateChangeBuilder exceptionFlag(String flag) { return this; }
            @Override public StateChangeBuilder attribute(String key, String value) { return this; }
            @Override public StateChangeBuilder attribute(String key, long value) { return this; }
            @Override public StateChangeBuilder attribute(String key, boolean value) { return this; }
            @Override public void record() { }
            @Override public java.util.concurrent.CompletionStage<BundleAdmissionReceipt> recordWithReceipt() {
                return java.util.concurrent.CompletableFuture.completedFuture(BundleAdmissionReceipt.rejected());
            }
        };
        private static final OperationRecorder NO_OP_OP_RECORDER = new OperationRecorder() {
            @Override public OperationRecorder kind(OperationKind kind) { return this; }
            @Override public OperationRecorder outcome(Outcome outcome) { return this; }
            @Override public OperationRecorder entityType(String entityType) { return this; }
            @Override public OperationRecorder entityId(String entityId) { return this; }
            @Override public OperationRecorder attribute(String key, String value) { return this; }
            @Override public OperationRecorder attribute(String key, long value) { return this; }
            @Override public OperationRecorder attribute(String key, boolean value) { return this; }
            @Override public void record() { }
            @Override public java.util.concurrent.CompletionStage<BundleAdmissionReceipt> recordWithReceipt() {
                return java.util.concurrent.CompletableFuture.completedFuture(BundleAdmissionReceipt.rejected());
            }
        };

        private NoOpDevScopeClient() {
        }

        @Override
        public boolean isEnabled() {
            return false;
        }

        @Override
        public StateChangeBuilder stateChange() {
            return NO_OP_STATE_BUILDER;
        }

        @Override
        public OperationRecorder operation(String operationName) {
            return NO_OP_OP_RECORDER;
        }
    }
}
