package io.devscope.invariants.context;

import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.invariant.StateTransitionView;

import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Immutable normalized domain state transition derived from a {@code DOMAIN_STATE_CHANGE} event.
 */
public record StateTransitionRecord(
    String sourceEventId,
    Optional<String> entityType,
    Optional<String> entityId,
    Optional<String> previousState,
    Optional<String> newState,
    Set<String> exceptionFlags,
    Optional<String> transactionId,
    Optional<String> traceId,
    Optional<String> correlationId,
    String operationName,
    Instant observedAt,
    Optional<Instant> sourceTimestamp,
    Optional<Long> monotonicTimeNanos,
    Optional<Long> sequenceNumber,
    String serviceName,
    Optional<String> serviceInstanceId,
    Outcome transactionOutcome,
    EvidenceOrigin origin,
    Map<String, String> scalarAttributes,
    Set<String> missingFields
) implements StateTransitionView {

    public StateTransitionRecord {
        Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
        entityType = entityType == null ? Optional.empty() : entityType;
        entityId = entityId == null ? Optional.empty() : entityId;
        previousState = previousState == null ? Optional.empty() : previousState;
        newState = newState == null ? Optional.empty() : newState;
        exceptionFlags = exceptionFlags == null ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(exceptionFlags));
        transactionId = transactionId == null ? Optional.empty() : transactionId;
        traceId = traceId == null ? Optional.empty() : traceId;
        correlationId = correlationId == null ? Optional.empty() : correlationId;
        Objects.requireNonNull(operationName, "operationName must not be null");
        Objects.requireNonNull(observedAt, "observedAt must not be null");
        sourceTimestamp = sourceTimestamp == null ? Optional.empty() : sourceTimestamp;
        monotonicTimeNanos = monotonicTimeNanos == null ? Optional.empty() : monotonicTimeNanos;
        sequenceNumber = sequenceNumber == null ? Optional.empty() : sequenceNumber;
        Objects.requireNonNull(serviceName, "serviceName must not be null");
        serviceInstanceId = serviceInstanceId == null ? Optional.empty() : serviceInstanceId;
        Objects.requireNonNull(transactionOutcome, "transactionOutcome must not be null");
        Objects.requireNonNull(origin, "origin must not be null");
        scalarAttributes = scalarAttributes == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(scalarAttributes));
        missingFields = missingFields == null ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(missingFields));
    }
}
