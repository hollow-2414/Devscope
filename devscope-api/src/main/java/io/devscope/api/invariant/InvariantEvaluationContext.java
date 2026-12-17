package io.devscope.api.invariant;

import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.Outcome;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Immutable evaluation snapshot supplied to {@link Invariant#evaluate(InvariantEvaluationContext)}.
 * Must never expose Spring beans, databases, network clients, or mutable internal buffers.
 */
public interface InvariantEvaluationContext {

    ScopeIdentity scope();

    Instant evaluationTime();

    EnvironmentScope environment();

    StateHistoryView stateHistory();

    List<EvidenceSummaryView> events();

    List<EvidenceSummaryView> eventsOfType(EventType eventType);

    List<EvidenceSummaryView> eventsByTransactionId(String transactionId);

    Optional<EvidenceSummaryView> findEventById(String eventId);

    Outcome transactionOutcome(String transactionId);

    CompletenessView completeness();

    OrderingView ordering();

    CorrelationView correlation();

    String nextEvaluationId();
}
