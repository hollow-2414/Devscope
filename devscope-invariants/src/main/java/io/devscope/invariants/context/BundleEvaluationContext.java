package io.devscope.invariants.context;

import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.Outcome;
import io.devscope.api.invariant.CompletenessView;
import io.devscope.api.invariant.CorrelationView;
import io.devscope.api.invariant.EnvironmentScope;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvidenceSummaryView;
import io.devscope.api.invariant.InvariantEvaluationContext;
import io.devscope.api.invariant.OrderingView;
import io.devscope.api.invariant.ScopeIdentity;
import io.devscope.api.invariant.StateHistoryView;
import io.devscope.api.invariant.StateTransitionView;
import io.devscope.core.id.IdGenerator;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.evidence.model.EvidenceBundle;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.invariants.ordering.CausalOrderAnalyzer;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Immutable {@link InvariantEvaluationContext} backed by a validated {@link EvidenceBundle}.
 * Indexes events once in O(N) without mutating or collapsing repeated operations.
 */
public final class BundleEvaluationContext implements InvariantEvaluationContext {

    private final ScopeIdentity scope;
    private final Instant evaluationTime;
    private final EnvironmentScope environment;
    private final IdGenerator idGenerator;
    private final List<EvidenceSummaryView> summaryEvents;
    private final Map<String, EvidenceSummaryView> summaryById;
    private final Map<EventType, List<EvidenceSummaryView>> summaryByType;
    private final Map<String, List<EvidenceSummaryView>> summaryByTxId;
    private final Map<String, Outcome> txOutcomes;
    private final Set<String> contradictoryTransactions;
    private final DefaultStateHistoryView stateHistory;
    private final DefaultCompletenessView completenessView;
    private final CausalOrderAnalyzer orderingAnalyzer;
    private final DefaultCorrelationView correlationView;

    private BundleEvaluationContext(
        ScopeIdentity scope,
        Instant evaluationTime,
        EnvironmentScope environment,
        IdGenerator idGenerator,
        EvidenceBundle bundle
    ) {
        this.scope = Objects.requireNonNull(scope, "scope must not be null");
        this.evaluationTime = Objects.requireNonNull(evaluationTime, "evaluationTime must not be null");
        this.environment = Objects.requireNonNull(environment, "environment must not be null");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator must not be null");
        Objects.requireNonNull(bundle, "bundle must not be null");

        List<EvidenceEvent> rawEvents = bundle.events();
        Map<String, EvidenceEvent> rawById = new HashMap<>(rawEvents.size());
        List<EvidenceSummaryView> summaries = new ArrayList<>(rawEvents.size());
        Map<String, EvidenceSummaryView> byId = new HashMap<>(rawEvents.size());
        Map<EventType, List<EvidenceSummaryView>> byType = new EnumMap<>(EventType.class);
        Map<String, List<EvidenceSummaryView>> byTx = new HashMap<>();

        Map<String, Boolean> txHasCommitSuccess = new HashMap<>();
        Map<String, Boolean> txHasCommitFailure = new HashMap<>();
        Map<String, Boolean> txHasRollback = new HashMap<>();

        for (EvidenceEvent event : rawEvents) {
            rawById.put(event.eventId(), event);
            EvidenceSummaryView summary = new DefaultEvidenceSummaryView(event);
            summaries.add(summary);
            byId.put(event.eventId(), summary);
            byType.computeIfAbsent(event.eventType(), k -> new ArrayList<>()).add(summary);

            if (event.execution().transactionId().isPresent()) {
                String txId = event.execution().transactionId().get();
                byTx.computeIfAbsent(txId, k -> new ArrayList<>()).add(summary);
                if (event.eventType() == EventType.TRANSACTION_COMMIT) {
                    if (event.operation().outcome() == Outcome.SUCCESS) {
                        txHasCommitSuccess.put(txId, Boolean.TRUE);
                    } else if (event.operation().outcome() == Outcome.FAILURE) {
                        txHasCommitFailure.put(txId, Boolean.TRUE);
                    }
                } else if (event.eventType() == EventType.TRANSACTION_ROLLBACK) {
                    txHasRollback.put(txId, Boolean.TRUE);
                }
            }
        }

        Map<String, Outcome> resolvedTxOutcomes = new HashMap<>();
        Set<String> contradictions = new HashSet<>();
        for (String txId : byTx.keySet()) {
            boolean committed = Boolean.TRUE.equals(txHasCommitSuccess.get(txId));
            boolean commitFailed = Boolean.TRUE.equals(txHasCommitFailure.get(txId));
            boolean rolledBack = Boolean.TRUE.equals(txHasRollback.get(txId));
            if (committed && (rolledBack || commitFailed)) {
                contradictions.add(txId);
                resolvedTxOutcomes.put(txId, Outcome.UNKNOWN);
            } else if (committed) {
                resolvedTxOutcomes.put(txId, Outcome.SUCCESS);
            } else if (rolledBack || commitFailed) {
                resolvedTxOutcomes.put(txId, Outcome.FAILURE);
            } else {
                resolvedTxOutcomes.put(txId, Outcome.UNKNOWN);
            }
        }

        List<StateTransitionRecord> transitions = new ArrayList<>();
        Map<String, StateTransitionView> transitionsByEventId = new HashMap<>();
        for (EvidenceEvent event : rawEvents) {
            if (event.eventType() == EventType.DOMAIN_STATE_CHANGE) {
                StateTransitionRecord record = toStateTransitionRecord(event, resolvedTxOutcomes);
                transitions.add(record);
                transitionsByEventId.put(event.eventId(), record);
            }
        }

        this.summaryEvents = List.copyOf(summaries);
        this.summaryById = Map.copyOf(byId);
        this.summaryByType = freezeListMap(byType);
        this.summaryByTxId = freezeListMap(byTx);
        this.txOutcomes = Map.copyOf(resolvedTxOutcomes);
        this.contradictoryTransactions = Set.copyOf(contradictions);
        this.stateHistory = new DefaultStateHistoryView(transitions);
        this.completenessView = new DefaultCompletenessView(bundle.completeness());
        this.orderingAnalyzer = new CausalOrderAnalyzer(rawEvents);
        this.correlationView = new DefaultCorrelationView(rawById, rawEvents, transitionsByEventId);
    }

    public static BundleEvaluationContext fromBundle(
        EvidenceBundle bundle,
        Instant evaluationTime,
        EnvironmentScope environment,
        IdGenerator idGenerator
    ) {
        return new BundleEvaluationContext(
            ScopeIdentity.bundleScope(EvaluationBoundary.BUNDLE_WINDOW),
            evaluationTime,
            environment,
            idGenerator,
            bundle
        );
    }

    public boolean hasContradictoryTransaction(String transactionId) {
        return contradictoryTransactions.contains(transactionId);
    }

    public Set<String> contradictoryTransactionIds() {
        return contradictoryTransactions;
    }

    @Override
    public ScopeIdentity scope() {
        return scope;
    }

    @Override
    public Instant evaluationTime() {
        return evaluationTime;
    }

    @Override
    public EnvironmentScope environment() {
        return environment;
    }

    @Override
    public StateHistoryView stateHistory() {
        return stateHistory;
    }

    @Override
    public List<EvidenceSummaryView> events() {
        return summaryEvents;
    }

    @Override
    public List<EvidenceSummaryView> eventsOfType(EventType eventType) {
        return summaryByType.getOrDefault(eventType, List.of());
    }

    @Override
    public List<EvidenceSummaryView> eventsByTransactionId(String transactionId) {
        return summaryByTxId.getOrDefault(transactionId, List.of());
    }

    @Override
    public Optional<EvidenceSummaryView> findEventById(String eventId) {
        return Optional.ofNullable(summaryById.get(eventId));
    }

    @Override
    public Outcome transactionOutcome(String transactionId) {
        if (transactionId == null || transactionId.isBlank()) {
            return Outcome.UNKNOWN;
        }
        return txOutcomes.getOrDefault(transactionId, Outcome.UNKNOWN);
    }

    @Override
    public CompletenessView completeness() {
        return completenessView;
    }

    @Override
    public OrderingView ordering() {
        return orderingAnalyzer;
    }

    @Override
    public CorrelationView correlation() {
        return correlationView;
    }

    @Override
    public String nextEvaluationId() {
        return idGenerator.newEventId();
    }

    private static StateTransitionRecord toStateTransitionRecord(
        EvidenceEvent event,
        Map<String, Outcome> txOutcomes
    ) {
        Map<String, String> scalars = new TreeMap<>();
        Set<String> exceptionFlags = new TreeSet<>();
        for (Map.Entry<String, AttributeValue> entry : event.attributes().entrySet()) {
            String key = entry.getKey();
            String val = attributeToString(entry.getValue());
            scalars.put(key, val);
            if ("exceptionFlag".equals(key) || "exception.flag".equals(key)) {
                if (!val.isBlank() && !"false".equalsIgnoreCase(val)) {
                    exceptionFlags.add(val);
                }
            } else if (key.startsWith("exception.") && "true".equalsIgnoreCase(val)) {
                exceptionFlags.add(key.substring("exception.".length()));
            }
        }
        Optional<String> prevState = Optional.ofNullable(scalars.get("previousState"))
            .or(() -> Optional.ofNullable(scalars.get("state.from")));
        Optional<String> nextState = Optional.ofNullable(scalars.get("newState"))
            .or(() -> Optional.ofNullable(scalars.get("state.to")));

        Outcome txOutcome = event.execution().transactionId()
            .map(txId -> txOutcomes.getOrDefault(txId, Outcome.UNKNOWN))
            .orElse(Outcome.UNKNOWN);

        return new StateTransitionRecord(
            event.eventId(),
            event.execution().entityType(),
            event.execution().entityId(),
            prevState,
            nextState,
            exceptionFlags,
            event.execution().transactionId(),
            event.execution().traceId(),
            event.execution().correlationId(),
            event.operation().name(),
            event.timing().observedAt(),
            event.timing().sourceTimestamp(),
            event.timing().monotonicTimeNanos(),
            event.timing().sequenceNumber(),
            event.service().name(),
            event.service().instanceId(),
            txOutcome,
            event.provenance().origin(),
            scalars,
            event.missingFields()
        );
    }

    private static String attributeToString(AttributeValue value) {
        return switch (value) {
            case AttributeValue.BooleanValue v -> Boolean.toString(v.value());
            case AttributeValue.IntegerValue v -> Long.toString(v.value());
            case AttributeValue.DecimalValue v -> v.value().toPlainString();
            case AttributeValue.StringValue v -> v.value();
            case AttributeValue.EnumValue v -> v.value();
            case AttributeValue.TokenizedIdValue v -> v.value();
        };
    }

    private static <K, V> Map<K, List<V>> freezeListMap(Map<K, List<V>> source) {
        Map<K, List<V>> frozen = new HashMap<>(source.size());
        for (Map.Entry<K, List<V>> entry : source.entrySet()) {
            frozen.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return Map.copyOf(frozen);
    }
}
