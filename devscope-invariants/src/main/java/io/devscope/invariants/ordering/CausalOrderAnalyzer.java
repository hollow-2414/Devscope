package io.devscope.invariants.ordering;

import io.devscope.api.evidence.RelationshipType;
import io.devscope.api.invariant.OrderingRelation;
import io.devscope.api.invariant.OrderingView;
import io.devscope.evidence.model.EvidenceEvent;
import io.devscope.evidence.model.EvidenceRelationship;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;

/**
 * Partial-order causal analyzer over normalized {@link EvidenceEvent}s.
 * <ul>
 *   <li>{@code CAUSED_BY} and {@code ASYNC_FOLLOWS_FROM} establish directed causal precedence.</li>
 *   <li>{@code PARENT_CHILD} / {@code parentSpanId} establish structural containment only (used to identify
 *       unordered siblings), never event-level mutation ordering.</li>
 *   <li>{@code CORRELATED_WITH} and {@code DERIVED_FROM} never establish execution order.</li>
 *   <li>{@code sequenceNumber} / {@code monotonicTimeNanos} establish local order only within the same
 *       {@code (service.name, service.instanceId)}.</li>
 * </ul>
 */
public final class CausalOrderAnalyzer implements OrderingView {

    private final Map<String, EvidenceEvent> byId;
    private final Map<String, Set<String>> causalReachableAfter;
    private final Map<String, Set<String>> structuralParents;
    private final Set<String> cyclicNodes;
    private final boolean hasContradiction;

    public CausalOrderAnalyzer(List<EvidenceEvent> events) {
        Objects.requireNonNull(events, "events must not be null");
        this.byId = new HashMap<>(events.size());
        Map<String, Set<String>> causalForward = new HashMap<>();
        this.structuralParents = new HashMap<>();

        for (EvidenceEvent event : events) {
            byId.put(event.eventId(), event);
            Set<String> parents = new HashSet<>();
            event.execution().parentSpanId().ifPresent(ps -> parents.add("span:" + ps));
            for (EvidenceRelationship rel : event.relationships()) {
                if (rel.type() == RelationshipType.CAUSED_BY
                    || rel.type() == RelationshipType.ASYNC_FOLLOWS_FROM) {
                    causalForward.computeIfAbsent(rel.targetEventId(), k -> new HashSet<>())
                        .add(event.eventId());
                } else if (rel.type() == RelationshipType.PARENT_CHILD) {
                    parents.add("event:" + rel.targetEventId());
                }
            }
            if (!parents.isEmpty()) {
                structuralParents.put(event.eventId(), parents);
            }
        }

        this.causalReachableAfter = computeReachability(causalForward);
        this.cyclicNodes = detectCycles(causalReachableAfter);
        this.hasContradiction = !cyclicNodes.isEmpty() || hasAnySequenceInversion();
    }

    @Override
    public OrderingRelation compare(String eventIdA, String eventIdB) {
        Objects.requireNonNull(eventIdA, "eventIdA must not be null");
        Objects.requireNonNull(eventIdB, "eventIdB must not be null");
        if (eventIdA.equals(eventIdB)) {
            return OrderingRelation.PARTIAL_UNORDERED;
        }
        if (cyclicNodes.contains(eventIdA) || cyclicNodes.contains(eventIdB)) {
            return OrderingRelation.CONTRADICTORY;
        }

        boolean aBeforeB = isCausallyReachable(eventIdA, eventIdB);
        boolean bBeforeA = isCausallyReachable(eventIdB, eventIdA);
        if (aBeforeB && bBeforeA) {
            return OrderingRelation.CONTRADICTORY;
        }

        Optional<Integer> localCmp = compareSameInstanceLocalOrder(eventIdA, eventIdB);
        if (aBeforeB) {
            if (localCmp.isPresent() && localCmp.get() > 0) {
                return OrderingRelation.CONTRADICTORY;
            }
            return OrderingRelation.KNOWN_CAUSAL_BEFORE;
        }
        if (bBeforeA) {
            if (localCmp.isPresent() && localCmp.get() < 0) {
                return OrderingRelation.CONTRADICTORY;
            }
            return OrderingRelation.KNOWN_CAUSAL_AFTER;
        }

        if (localCmp.isPresent()) {
            int cmp = localCmp.get();
            if (cmp < 0) {
                return OrderingRelation.KNOWN_LOCAL_SEQUENCE_BEFORE;
            }
            if (cmp > 0) {
                return OrderingRelation.KNOWN_LOCAL_SEQUENCE_AFTER;
            }
        }

        if (shareStructuralParent(eventIdA, eventIdB)) {
            return OrderingRelation.PARTIAL_UNORDERED;
        }
        return OrderingRelation.AMBIGUOUS;
    }

    @Override
    public boolean hasContradiction() {
        return hasContradiction;
    }

    private boolean isCausallyReachable(String from, String to) {
        return causalReachableAfter.getOrDefault(from, Set.of()).contains(to);
    }

    private boolean shareStructuralParent(String eventIdA, String eventIdB) {
        Set<String> parentsA = structuralParents.getOrDefault(eventIdA, Set.of());
        Set<String> parentsB = structuralParents.getOrDefault(eventIdB, Set.of());
        for (String p : parentsA) {
            if (parentsB.contains(p)) {
                return true;
            }
        }
        return false;
    }

    private Optional<Integer> compareSameInstanceLocalOrder(String eventIdA, String eventIdB) {
        EvidenceEvent a = byId.get(eventIdA);
        EvidenceEvent b = byId.get(eventIdB);
        if (a == null || b == null) {
            return Optional.empty();
        }
        Optional<String> instA = a.service().instanceId();
        Optional<String> instB = b.service().instanceId();
        if (instA.isEmpty() || instB.isEmpty()) {
            return Optional.empty();
        }
        if (!a.service().name().equals(b.service().name()) || !instA.get().equals(instB.get())) {
            return Optional.empty();
        }
        if (a.timing().sequenceNumber().isPresent() && b.timing().sequenceNumber().isPresent()) {
            int cmp = Long.compare(a.timing().sequenceNumber().get(), b.timing().sequenceNumber().get());
            if (cmp != 0) {
                return Optional.of(cmp);
            }
        }
        if (a.timing().monotonicTimeNanos().isPresent() && b.timing().monotonicTimeNanos().isPresent()) {
            int cmp = Long.compare(a.timing().monotonicTimeNanos().get(), b.timing().monotonicTimeNanos().get());
            if (cmp != 0) {
                return Optional.of(cmp);
            }
        }
        return Optional.empty();
    }

    private boolean hasAnySequenceInversion() {
        for (Map.Entry<String, Set<String>> entry : causalReachableAfter.entrySet()) {
            String from = entry.getKey();
            for (String to : entry.getValue()) {
                Optional<Integer> cmp = compareSameInstanceLocalOrder(from, to);
                if (cmp.isPresent() && cmp.get() > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Map<String, Set<String>> computeReachability(Map<String, Set<String>> forward) {
        Map<String, Set<String>> reachable = new HashMap<>();
        for (String start : forward.keySet()) {
            Set<String> visited = new HashSet<>();
            Queue<String> queue = new ArrayDeque<>(forward.getOrDefault(start, Set.of()));
            while (!queue.isEmpty()) {
                String next = queue.poll();
                if (visited.add(next)) {
                    queue.addAll(forward.getOrDefault(next, Set.of()));
                }
            }
            reachable.put(start, visited);
        }
        return reachable;
    }

    private static Set<String> detectCycles(Map<String, Set<String>> reachable) {
        Set<String> cycles = new HashSet<>();
        for (Map.Entry<String, Set<String>> entry : reachable.entrySet()) {
            if (entry.getValue().contains(entry.getKey())) {
                cycles.add(entry.getKey());
            }
        }
        return cycles;
    }
}
