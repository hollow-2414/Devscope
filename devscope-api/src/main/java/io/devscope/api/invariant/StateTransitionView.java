package io.devscope.api.invariant;

import io.devscope.api.evidence.EvidenceOrigin;
import io.devscope.api.evidence.Outcome;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable read-only view of a normalized domain state transition derived from evidence.
 * Missing fields remain explicitly empty or {@link Outcome#UNKNOWN}; never synthesized.
 */
public interface StateTransitionView {

    String sourceEventId();

    Optional<String> entityType();

    Optional<String> entityId();

    Optional<String> previousState();

    Optional<String> newState();

    Set<String> exceptionFlags();

    Optional<String> transactionId();

    Optional<String> traceId();

    Optional<String> correlationId();

    String operationName();

    Instant observedAt();

    Optional<Instant> sourceTimestamp();

    Optional<Long> monotonicTimeNanos();

    Optional<Long> sequenceNumber();

    String serviceName();

    Optional<String> serviceInstanceId();

    Outcome transactionOutcome();

    EvidenceOrigin origin();

    Map<String, String> scalarAttributes();

    Set<String> missingFields();
}
