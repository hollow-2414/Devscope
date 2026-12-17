package io.devscope.api.capture;

/**
 * Explicit synchronous scope for grouping related domain observations into one evaluation unit.
 * A scope is submitted only after {@link #complete()} is called. Closing an incomplete scope
 * abandons it; asynchronous propagation is intentionally not part of this contract.
 */
public interface WorkflowScope extends AutoCloseable {

    StateChangeBuilder stateChange();

    void complete();

    boolean isComplete();

    @Override
    void close();

    static WorkflowScope noOp() {
        return new WorkflowScope() {
            private final StateChangeBuilder builder = new StateChangeBuilder() {
                @Override public StateChangeBuilder entityType(String value) { return this; }
                @Override public StateChangeBuilder entityId(String value) { return this; }
                @Override public StateChangeBuilder previousState(String value) { return this; }
                @Override public StateChangeBuilder newState(String value) { return this; }
                @Override public StateChangeBuilder operation(String value) { return this; }
                @Override public StateChangeBuilder exceptionFlag(String value) { return this; }
                @Override public StateChangeBuilder attribute(String key, String value) { return this; }
                @Override public StateChangeBuilder attribute(String key, long value) { return this; }
                @Override public StateChangeBuilder attribute(String key, boolean value) { return this; }
                @Override public void record() { }
            };
            private boolean complete;

            @Override public StateChangeBuilder stateChange() { return builder; }
            @Override public void complete() { complete = true; }
            @Override public boolean isComplete() { return complete; }
            @Override public void close() { }
        };
    }
}
