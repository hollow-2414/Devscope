package io.devscope.api.invariant;

import io.devscope.api.evidence.CompletenessStatus;
import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable read-only view of a normalized evidence event exposed to invariants without
 * coupling {@code devscope-api} to {@code devscope-evidence} implementation classes.
 */
public interface EvidenceSummaryView {

    String eventId();

    EventType eventType();

    String operationName();

    OperationKind operationKind();

    Outcome outcome();

    String serviceName();

    Optional<String> serviceInstanceId();

    Instant observedAt();

    Optional<Instant> sourceTimestamp();

    Optional<Long> monotonicTimeNanos();

    Optional<Long> sequenceNumber();

    Optional<String> traceId();

    Optional<String> spanId();

    Optional<String> parentSpanId();

    Optional<String> transactionId();

    Optional<String> messageId();

    Optional<String> correlationId();

    Optional<String> entityType();

    Optional<String> entityId();

    EvidenceOrigin origin();

    CompletenessStatus completenessStatus();

    Set<String> missingFields();

    Optional<String> scalarAttribute(String key);

    Optional<Long> integerAttribute(String key);

    Optional<BigDecimal> decimalAttribute(String key);

    Optional<Boolean> booleanAttribute(String key);
}
