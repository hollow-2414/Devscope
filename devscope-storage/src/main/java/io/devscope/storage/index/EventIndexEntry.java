package io.devscope.storage.index;

import io.devscope.api.evidence.EventType;
import io.devscope.evidence.model.EvidenceEvent;

import java.time.Instant;
import java.util.Optional;

/**
 * Indexed metadata for a single persisted {@link EvidenceEvent}. Contains only correlation and
 * already-tokenized identifiers—never raw attributes or secret payloads.
 */
public record EventIndexEntry(
    String eventId,
    String bundleId,
    long segmentId,
    long offset,
    int payloadCrc32c,
    Instant observedAt,
    EventType eventType,
    String serviceName,
    Optional<String> traceId,
    Optional<String> transactionId,
    Optional<String> correlationId,
    Optional<String> entityType,
    Optional<String> entityId
) {
    public static EventIndexEntry from(
        String bundleId,
        long segmentId,
        long offset,
        int payloadCrc32c,
        EvidenceEvent event
    ) {
        return new EventIndexEntry(
            event.eventId(),
            bundleId,
            segmentId,
            offset,
            payloadCrc32c,
            event.timing().observedAt(),
            event.eventType(),
            event.service().name(),
            event.execution().traceId(),
            event.execution().transactionId(),
            event.execution().correlationId(),
            event.execution().entityType(),
            event.execution().entityId()
        );
    }
}
