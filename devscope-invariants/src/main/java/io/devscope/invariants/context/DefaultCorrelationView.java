package io.devscope.invariants.context;

import io.devscope.api.evidence.RelationshipType;
import io.devscope.api.invariant.CorrelationMatch;
import io.devscope.api.invariant.CorrelationMatchBasis;
import io.devscope.api.invariant.CorrelationView;
import io.devscope.api.invariant.StateTransitionView;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceRelationship;
import io.devscope.evidence.model.RelationshipTargetScope;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Surfaces explicit correlation candidates without conflating association with causal ordering
 * or identical business-operation identity. Never matches by {@code traceId} alone.
 */
public final class DefaultCorrelationView implements CorrelationView {

    private final Map<String, EvidenceEvent> byId;
    private final List<EvidenceEvent> allEvents;
    private final Map<String, StateTransitionView> transitionsBySourceEventId;

    public DefaultCorrelationView(
        Map<String, EvidenceEvent> byId,
        List<EvidenceEvent> allEvents,
        Map<String, StateTransitionView> transitionsBySourceEventId
    ) {
        this.byId = Map.copyOf(Objects.requireNonNull(byId));
        this.allEvents = List.copyOf(Objects.requireNonNull(allEvents));
        this.transitionsBySourceEventId = Map.copyOf(Objects.requireNonNull(transitionsBySourceEventId));
    }

    @Override
    public List<CorrelationMatch> findMatchesForEvent(String eventId) {
        Objects.requireNonNull(eventId, "eventId must not be null");
        EvidenceEvent source = byId.get(eventId);
        if (source == null) {
            return List.of();
        }

        List<CorrelationMatch> matches = new ArrayList<>();

        // 1. Explicit causal or correlated relationships (directed from source or incoming to source)
        for (EvidenceRelationship rel : source.relationships()) {
            if (!isLocallyResolvable(rel)) {
                continue;
            }
            if (rel.type() == RelationshipType.CAUSED_BY || rel.type() == RelationshipType.ASYNC_FOLLOWS_FROM) {
                matches.add(new CorrelationMatch(
                    CorrelationMatchBasis.EXPLICIT_CAUSAL_LINK,
                    source.eventId(),
                    rel.targetEventId(),
                    rel.correlationKey(),
                    List.of(rel.targetEventId())
                ));
            } else if (rel.type() == RelationshipType.CORRELATED_WITH) {
                matches.add(new CorrelationMatch(
                    CorrelationMatchBasis.CORRELATED_RELATIONSHIP,
                    source.eventId(),
                    rel.targetEventId(),
                    rel.correlationKey(),
                    List.of(rel.targetEventId())
                ));
            }
        }
        for (EvidenceEvent candidate : allEvents) {
            if (candidate.eventId().equals(eventId)) {
                continue;
            }
            for (EvidenceRelationship rel : candidate.relationships()) {
                if (isLocallyResolvable(rel) && eventId.equals(rel.targetEventId())) {
                    if (rel.type() == RelationshipType.CAUSED_BY || rel.type() == RelationshipType.ASYNC_FOLLOWS_FROM) {
                        matches.add(new CorrelationMatch(
                            CorrelationMatchBasis.EXPLICIT_CAUSAL_LINK,
                            source.eventId(),
                            candidate.eventId(),
                            rel.correlationKey(),
                            List.of(candidate.eventId())
                        ));
                    } else if (rel.type() == RelationshipType.CORRELATED_WITH) {
                        matches.add(new CorrelationMatch(
                            CorrelationMatchBasis.CORRELATED_RELATIONSHIP,
                            source.eventId(),
                            candidate.eventId(),
                            rel.correlationKey(),
                            List.of(candidate.eventId())
                        ));
                    }
                }
            }
        }

        // 2. Shared transactionId + (entityType, entityId)
        if (source.execution().transactionId().isPresent()
            && source.execution().entityType().isPresent()
            && source.execution().entityId().isPresent()) {
            String txId = source.execution().transactionId().get();
            String eType = source.execution().entityType().get();
            String eId = source.execution().entityId().get();
            for (EvidenceEvent candidate : allEvents) {
                if (!candidate.eventId().equals(eventId)
                    && candidate.execution().transactionId().map(txId::equals).orElse(false)
                    && candidate.execution().entityType().map(eType::equals).orElse(false)
                    && candidate.execution().entityId().map(eId::equals).orElse(false)) {
                    matches.add(new CorrelationMatch(
                        CorrelationMatchBasis.TRANSACTION_AND_ENTITY,
                        source.eventId(),
                        candidate.eventId(),
                        Optional.of(txId),
                        List.of(candidate.eventId())
                    ));
                }
            }
        }

        // 3. Shared correlationId + (entityType, entityId)
        if (source.execution().correlationId().isPresent()
            && source.execution().entityType().isPresent()
            && source.execution().entityId().isPresent()) {
            String corrId = source.execution().correlationId().get();
            String eType = source.execution().entityType().get();
            String eId = source.execution().entityId().get();
            for (EvidenceEvent candidate : allEvents) {
                if (!candidate.eventId().equals(eventId)
                    && candidate.execution().correlationId().map(corrId::equals).orElse(false)
                    && candidate.execution().entityType().map(eType::equals).orElse(false)
                    && candidate.execution().entityId().map(eId::equals).orElse(false)) {
                    matches.add(new CorrelationMatch(
                        CorrelationMatchBasis.CORRELATION_AND_ENTITY,
                        source.eventId(),
                        candidate.eventId(),
                        Optional.of(corrId),
                        List.of(candidate.eventId())
                    ));
                }
            }
        }

        // 4. Shared messageId (association only; does not prove same operation or causal order)
        if (source.execution().messageId().isPresent()) {
            String msgId = source.execution().messageId().get();
            for (EvidenceEvent candidate : allEvents) {
                if (!candidate.eventId().equals(eventId)
                    && candidate.execution().messageId().map(msgId::equals).orElse(false)) {
                    matches.add(new CorrelationMatch(
                        CorrelationMatchBasis.MESSAGE_ID,
                        source.eventId(),
                        candidate.eventId(),
                        Optional.of(msgId),
                        List.of(candidate.eventId())
                    ));
                }
            }
        }

        return List.copyOf(matches);
    }

    @Override
    public List<StateTransitionView> findStateTransitionsForEvent(String eventId) {
        Set<String> targetIds = new LinkedHashSet<>();
        for (CorrelationMatch match : findMatchesForEvent(eventId)) {
            targetIds.add(match.targetEventId());
        }
        List<StateTransitionView> result = new ArrayList<>();
        for (String targetId : targetIds) {
            StateTransitionView view = transitionsBySourceEventId.get(targetId);
            if (view != null) {
                result.add(view);
            }
        }
        return List.copyOf(result);
    }

    private static boolean isLocallyResolvable(EvidenceRelationship relationship) {
        return relationship.targetScope() == RelationshipTargetScope.SAME_BUNDLE
            || relationship.targetScope() == RelationshipTargetScope.UNKNOWN;
    }
}
