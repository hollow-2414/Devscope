package io.devscope.invariants.context;

import io.devscope.api.invariant.StateHistoryView;
import io.devscope.api.invariant.StateTransitionView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable {@link StateHistoryView} preserving all {@link StateTransitionRecord}s in recorded order
 * without collapsing repeated operations.
 */
public final class DefaultStateHistoryView implements StateHistoryView {

    private final List<StateTransitionView> transitions;
    private final Map<EntityKey, List<StateTransitionView>> byEntity;

    public DefaultStateHistoryView(List<StateTransitionRecord> records) {
        Objects.requireNonNull(records, "records must not be null");
        this.transitions = List.copyOf(records);
        Map<EntityKey, List<StateTransitionView>> grouped = new HashMap<>();
        for (StateTransitionRecord record : records) {
            if (record.entityType().isPresent() && record.entityId().isPresent()) {
                EntityKey key = new EntityKey(record.entityType().get(), record.entityId().get());
                grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(record);
            }
        }
        Map<EntityKey, List<StateTransitionView>> frozen = new HashMap<>();
        for (Map.Entry<EntityKey, List<StateTransitionView>> entry : grouped.entrySet()) {
            frozen.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        this.byEntity = Map.copyOf(frozen);
    }

    @Override
    public List<StateTransitionView> transitions() {
        return transitions;
    }

    @Override
    public List<StateTransitionView> transitionsForEntity(String entityType, String entityId) {
        Objects.requireNonNull(entityType, "entityType must not be null");
        Objects.requireNonNull(entityId, "entityId must not be null");
        return byEntity.getOrDefault(new EntityKey(entityType, entityId), List.of());
    }

    private record EntityKey(String entityType, String entityId) {
    }
}
