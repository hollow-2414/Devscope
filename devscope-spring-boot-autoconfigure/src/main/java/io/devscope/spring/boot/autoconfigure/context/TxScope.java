package io.devscope.spring.boot.autoconfigure.context;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Represents one physical Spring transaction lifecycle with an idempotent terminal-emission guard.
 */
public final class TxScope {

    private final String transactionId;
    private final AtomicBoolean terminalEmitted = new AtomicBoolean(false);
    private final AtomicBoolean unknownCompletion = new AtomicBoolean(false);

    public TxScope(String transactionId) {
        if (transactionId == null || transactionId.isBlank()) {
            throw new IllegalArgumentException("transactionId must not be blank");
        }
        this.transactionId = transactionId;
    }

    public String transactionId() {
        return transactionId;
    }

    public boolean markTerminalEmitted() {
        return terminalEmitted.compareAndSet(false, true);
    }

    public void markUnknownCompletion() {
        unknownCompletion.set(true);
    }

    public boolean isUnknownCompletion() {
        return unknownCompletion.get();
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof TxScope other && Objects.equals(transactionId, other.transactionId));
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(transactionId);
    }
}
