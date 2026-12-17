package io.devscope.storage.query;

import io.devscope.api.evidence.EventType;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Bounded query specification for local evidence retrieval.
 */
public record EvidenceQuery(
    Optional<String> eventId,
    Optional<String> bundleId,
    Optional<String> traceId,
    Optional<String> transactionId,
    Optional<String> correlationId,
    Optional<String> entityType,
    Optional<String> entityId,
    Optional<EventType> eventType,
    Optional<String> serviceName,
    Optional<Instant> fromObservedAt,
    Optional<Instant> toObservedAt,
    int limit,
    Optional<String> cursor
) {
    public EvidenceQuery {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be > 0");
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private Optional<String> eventId = Optional.empty();
        private Optional<String> bundleId = Optional.empty();
        private Optional<String> traceId = Optional.empty();
        private Optional<String> transactionId = Optional.empty();
        private Optional<String> correlationId = Optional.empty();
        private Optional<String> entityType = Optional.empty();
        private Optional<String> entityId = Optional.empty();
        private Optional<EventType> eventType = Optional.empty();
        private Optional<String> serviceName = Optional.empty();
        private Optional<Instant> fromObservedAt = Optional.empty();
        private Optional<Instant> toObservedAt = Optional.empty();
        private int limit = 100;
        private Optional<String> cursor = Optional.empty();

        private Builder() {
        }

        public Builder eventId(String eventId) {
            this.eventId = Optional.ofNullable(eventId);
            return this;
        }

        public Builder bundleId(String bundleId) {
            this.bundleId = Optional.ofNullable(bundleId);
            return this;
        }

        public Builder traceId(String traceId) {
            this.traceId = Optional.ofNullable(traceId);
            return this;
        }

        public Builder transactionId(String transactionId) {
            this.transactionId = Optional.ofNullable(transactionId);
            return this;
        }

        public Builder correlationId(String correlationId) {
            this.correlationId = Optional.ofNullable(correlationId);
            return this;
        }

        public Builder entityType(String entityType) {
            this.entityType = Optional.ofNullable(entityType);
            return this;
        }

        public Builder entityId(String entityId) {
            this.entityId = Optional.ofNullable(entityId);
            return this;
        }

        public Builder eventType(EventType eventType) {
            this.eventType = Optional.ofNullable(eventType);
            return this;
        }

        public Builder serviceName(String serviceName) {
            this.serviceName = Optional.ofNullable(serviceName);
            return this;
        }

        public Builder fromObservedAt(Instant fromObservedAt) {
            this.fromObservedAt = Optional.ofNullable(fromObservedAt);
            return this;
        }

        public Builder toObservedAt(Instant toObservedAt) {
            this.toObservedAt = Optional.ofNullable(toObservedAt);
            return this;
        }

        public Builder limit(int limit) {
            this.limit = limit;
            return this;
        }

        public Builder cursor(String cursor) {
            this.cursor = Optional.ofNullable(cursor);
            return this;
        }

        public EvidenceQuery build() {
            return new EvidenceQuery(
                eventId,
                bundleId,
                traceId,
                transactionId,
                correlationId,
                entityType,
                entityId,
                eventType,
                serviceName,
                fromObservedAt,
                toObservedAt,
                limit,
                cursor
            );
        }
    }
}
