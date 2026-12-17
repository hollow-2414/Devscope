package io.devscope.spring.boot.autoconfigure.context;

import java.util.Optional;

/**
 * Immutable snapshot of the active request/operation execution context on a thread.
 */
public record ExecutionScope(
    Optional<String> traceId,
    Optional<String> spanId,
    Optional<String> parentSpanId,
    Optional<String> correlationId,
    Optional<String> causedByEventId
) {
    public ExecutionScope {
        traceId = traceId == null ? Optional.empty() : traceId;
        spanId = spanId == null ? Optional.empty() : spanId;
        parentSpanId = parentSpanId == null ? Optional.empty() : parentSpanId;
        correlationId = correlationId == null ? Optional.empty() : correlationId;
        causedByEventId = causedByEventId == null ? Optional.empty() : causedByEventId;
    }

    public static ExecutionScope empty() {
        return new ExecutionScope(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
    }
}
